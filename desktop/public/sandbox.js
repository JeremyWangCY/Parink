// Parink template sandbox bridge. Kept in a separate file so the main app CSP
// does not need to allow inline scripts just for this hidden window.
(function () {
  const bridge = window.__TAURI_INTERNALS__;
  if (!bridge || typeof bridge.invoke !== 'function') {
    document.title = 'Parink Template Sandbox — no IPC bridge';
    return;
  }
  const hostInvoke = bridge.invoke.bind(bridge);

  function debug(text) {
    try { hostInvoke('sandbox_debug', { text: String(text) }); } catch (_) {}
  }

  window.addEventListener('error', function (event) {
    debug('window-error: ' + (event.message || '') + ' @ ' + (event.filename || ''));
  });

  debug('script-start; runtime=' + typeof window.ParinkTemplate + '; ejs=' + typeof window.ejs);

  window.__parinkRender = function (id, input) {
    Promise.resolve()
      .then(function () { return window.ParinkTemplate.run(input); })
      .then(function (output) { send(id, output, null); })
      .catch(function (err) {
        const text = err && (err.stack || err.message) ? (err.stack || err.message) : String(err);
        send(id, null, text);
      });
  };

  window.__parinkPluginRun = function (id, source, event, payload, storage, policyText) {
    const policy = JSON.parse(policyText || '{}');
    Promise.resolve()
      .then(function () {
        // 第一个形参是旧插件文件用的别名 gorp，第二个是当前 SDK 名 parink。
        const factory = new Function('gorp', 'parink', 'console', String(source) + '\n//# sourceURL=parink-plugin-' + id + '.js');
        factory(window.gorp, window.parink, window.console);
        return window.__parinkStart(event, JSON.stringify(payload || {}), storage || '{}', JSON.stringify(policy.config || {}));
      })
      .then(async function (first) {
        let reply = String(first);
        let rounds = 0;
        while (true) {
          const step = JSON.parse(reply);
          if (step.done) {
            sendPlugin(id, step, null);
            return;
          }
          if (++rounds > 40) throw new Error('插件请求次数超过上限');
          const responses = await hostInvoke('plugin_requests', {
            id: id,
            requests: step.requests || [],
            policy: policy,
            profileId: policy.profileId || null,
          });
          reply = String(await window.__parinkResume(JSON.stringify(responses)));
        }
      })
      .catch(function (err) {
        sendPlugin(id, null, err && (err.stack || err.message) ? (err.stack || err.message) : String(err));
      });
  };

  function sendPlugin(id, step, error) {
    hostInvoke('plugin_result', {
      id,
      result: step == null ? null : JSON.stringify(step),
      error: error == null ? null : String(error),
    }).catch(function () { /* the host may already have timed out */ });
  }

  function send(id, result, error) {
    hostInvoke('template_result', {
      id,
      result: result == null ? null : String(result),
      error: error == null ? null : String(error),
    }).catch(function () { /* the host may already have timed out */ });
  }

  hostInvoke('sandbox_ready', {}).then(function () {
    // Card templates never need the host bridge. Keep the object for Tauri's
    // own callback plumbing but replace invoke with a narrow allow-list, so a
    // template cannot call generate/read files/change settings through it.
    try {
      bridge.invoke = function (name, args, options) {
        if (name === 'template_result' || name === 'sandbox_debug' || name === 'plugin_result' || name === 'plugin_requests') {
          return hostInvoke(name, args, options);
        }
        return Promise.reject(new Error('Parink sandbox: host command blocked'));
      };
    } catch (_) {}
    debug('sandbox-ready; invoke=' + typeof bridge.invoke + '; keys=' + Object.keys(bridge).join(','));
  }).catch(function (err) {
    debug('ready-failed: ' + String(err));
  });
})();
