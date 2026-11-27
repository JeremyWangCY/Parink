import { useEffect } from 'react';
import { invoke } from '@tauri-apps/api/core';
import { listen } from '@tauri-apps/api/event';
import { api } from '../lib/api';

interface MobilePluginJob {
  id: string;
  pluginId: string;
  source: string;
  event: string;
  payload: unknown;
  storage: string;
  policy: Record<string, unknown>;
}

let cachedRuntimeCode: Promise<string> | null = null;

function loadPluginRuntimeCode(): Promise<string> {
  if (!cachedRuntimeCode) {
    cachedRuntimeCode = fetch('/template/plugin-runtime.js')
      .then((res) => {
        if (!res.ok) throw new Error(`无法加载插件运行时 (${res.status})`);
        return res.text();
      })
      .catch((err) => {
        cachedRuntimeCode = null;
        throw err;
      });
  }
  return cachedRuntimeCode;
}

function escapeScriptClose(code: string): string {
  return code.replace(/<\/script/gi, '<\\/script');
}

function runJobInIframe(job: MobilePluginJob, runtimeCode: string): Promise<void> {
  return new Promise((resolve) => {
    const iframe = document.createElement('iframe');
    iframe.setAttribute('sandbox', 'allow-scripts');
    iframe.style.display = 'none';
    const jobIdLit = JSON.stringify(job.id);
    const cleanup = () => {
      window.removeEventListener('message', onMessage);
      iframe.remove();
      resolve();
    };
    const finish = (result: unknown | null, error: string | null) => {
      void invoke('plugin_result', {
        id: job.id,
        result: result == null ? null : JSON.stringify(result),
        error,
      }).finally(cleanup);
    };

    let rounds = 0;
    const onMessage = (ev: MessageEvent) => {
      if (ev.source !== iframe.contentWindow) return;
      const msg = ev.data as { __parinkPlugin?: string; kind?: string; step?: { done?: boolean; requests?: unknown[] }; error?: string } | null;
      if (!msg || msg.__parinkPlugin !== job.id) return;
      if (msg.kind === 'error') {
        finish(null, msg.error || '插件运行失败');
        return;
      }
      if (msg.kind === 'step' && msg.step) {
        if (msg.step.done) {
          finish(msg.step, null);
          return;
        }
        if (++rounds > 40) {
          finish(null, '插件请求次数超过上限');
          return;
        }
        const profileId = typeof job.policy.profileId === 'string' ? job.policy.profileId : undefined;
        void api
          .pluginRequests(job.id, msg.step.requests || [], job.policy, profileId)
          .then((responses) => {
            iframe.contentWindow?.postMessage(
              { __parinkResume: job.id, responses: JSON.stringify(responses) },
              '*',
            );
          })
          .catch((err) => finish(null, String(err)));
      }
    };

    window.addEventListener('message', onMessage);
    const boot = `(function(){
      var JID=${jobIdLit};
      var SRC=${JSON.stringify(job.source)};
      var EVT=${JSON.stringify(job.event)};
      var PAYLOAD=${JSON.stringify(JSON.stringify(job.payload ?? {}))};
      var STORAGE=${JSON.stringify(job.storage || '{}')};
      var CFG=${JSON.stringify(JSON.stringify((job.policy && job.policy.config) || {}))};
      function post(m){ window.parent.postMessage(Object.assign({__parinkPlugin:JID}, m), '*'); }
      window.addEventListener('message', function(ev){
        if (ev.source !== window.parent) return;
        var d = ev.data;
        if (!d || d.__parinkResume !== JID) return;
        Promise.resolve()
          .then(function(){ return window.__gorpResume(d.responses); })
          .then(function(reply){ post({ kind: 'step', step: JSON.parse(String(reply)) }); })
          .catch(function(e){ post({ kind: 'error', error: String((e && e.message) || e) }); });
      });
      Promise.resolve()
        .then(function(){
          var fn = new Function('gorp', 'parink', 'console', SRC);
          fn(window.gorp, window.parink || window.gorp, window.console);
          return window.__gorpStart(EVT, PAYLOAD, STORAGE, CFG);
        })
        .then(function(reply){ post({ kind: 'step', step: JSON.parse(String(reply)) }); })
        .catch(function(e){ post({ kind: 'error', error: String((e && e.message) || e) }); });
    })();`;

    iframe.srcdoc = `<!doctype html><html><head><meta charset="utf-8"><script>${escapeScriptClose(runtimeCode)}</script><script>${escapeScriptClose(boot)}</script></head><body></body></html>`;
    document.body.appendChild(iframe);
  });
}

/**
 * 移动端（Android）隔离插件沙箱桥接器：
 * 监听后端发出的 `parink-mobile-plugin-run` 事件，在 `sandbox="allow-scripts"` 的
 * 不可见 iframe 中运行与桌面端完全一致的 `plugin-runtime.js`，让社区插件双端通用。
 */
export function MobilePluginBridge() {
  useEffect(() => {
    let active = true;
    let unlisten: (() => void) | null = null;
    void listen<MobilePluginJob>('parink-mobile-plugin-run', (event) => {
      if (!active) return;
      const job = event.payload;
      void loadPluginRuntimeCode()
        .then((code) => runJobInIframe(job, code))
        .catch((err) => {
          void invoke('plugin_result', {
            id: job.id,
            result: null,
            error: String(err),
          });
        });
    }).then((fn) => {
      if (active) unlisten = fn;
      else fn();
    }).catch(() => {});
    return () => {
      active = false;
      unlisten?.();
    };
  }, []);
  return null;
}
