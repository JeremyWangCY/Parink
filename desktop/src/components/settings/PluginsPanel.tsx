import { useCallback, useEffect, useState } from 'react';
import { open as pickFile } from '@tauri-apps/plugin-dialog';
import { Activity, ChevronDown, ChevronRight, Plug, Plus, Save, Trash2 } from '../icons';
import { api } from '../../lib/api';
import type { DocumentSummary, PluginConfigBundle, PluginContributionBundle, PluginSourcePreview } from '../../types';
import { WEB_SEARCH_PLUGIN_ID } from '../../lib/webSearch';
import { isBuiltinPluginId } from '../../lib/plugins';
import { Select } from '../Select';
import { Stepper } from '../Stepper';
import { Switch } from '../Switch';
import { useConfirm } from '../ConfirmDialog';

export function PluginsPanel({
  settings,
  saveSetting,
  plugins,
  onSavePlugin,
  onDeletePlugin,
  onReload,
  profileId,
  notify,
}: {
  settings: Record<string, string>;
  saveSetting: (key: string, value: string | null) => Promise<void>;
  plugins: DocumentSummary[];
  onSavePlugin: (name: string, data: unknown) => Promise<void>;
  onDeletePlugin: (name: string) => Promise<void>;
  onReload: () => Promise<void>;
  profileId: string;
  notify: (message: string) => void;
}) {
  const confirm = useConfirm();
  const [name, setName] = useState('');
  const [source, setSource] = useState(`/*@gorp {"id":"smoke-test","name":"冒烟测试","version":"1","description":"检查插件沙箱能否运行","permissions":["storage","prompt"],"hooks":["prompt"]} */
gorp.on('prompt', function (turn) {
  gorp.storage.runs = (gorp.storage.runs || 0) + 1
  gorp.toast('插件已运行 ' + gorp.storage.runs + ' 次')
  return '这是插件的提示词备注：保持角色语气。'
})
`);
  const [importUrl, setImportUrl] = useState('');
  const [importing, setImporting] = useState(false);
  const [result, setResult] = useState('');
  // enabled：true/false 来自后端文档；null = 列表摘要未回传 enabled 字段，状态未知，不写死 true。
  const [enabledMap, setEnabledMap] = useState<Record<string, boolean | null>>({});

  const hydrate = useCallback(async () => {
    for (const item of plugins) {
      const summary = item as DocumentSummary & { enabled?: boolean };
      if (typeof summary.enabled === 'boolean') {
        setEnabledMap((current) => ({ ...current, [item.id]: summary.enabled as boolean }));
        continue;
      }
      try {
        const raw = await api.readPlugin(item.id);
        const doc = typeof raw === 'string' && raw ? (JSON.parse(raw) as { enabled?: boolean } | null) : null;
        const enabledVal = doc && typeof doc.enabled === 'boolean' ? doc.enabled : null;
        setEnabledMap((current) => ({ ...current, [item.id]: enabledVal }));
      } catch {
        setEnabledMap((current) => ({ ...current, [item.id]: null }));
      }
    }
  }, [plugins]);

  useEffect(() => { void hydrate(); }, [hydrate]);

  const header = source.match(/^[\s]*\/\*@(?:parink|gorp)\s*([\s\S]*?)\*\//);
  let manifest: { id?: string; name?: string; permissions?: string[]; hooks?: string[] } = {};
  try { manifest = header ? JSON.parse(header[1]) : {}; } catch { manifest = {}; }
  const load = async (id: string) => {
    try {
      const raw = await api.readPlugin(id);
      const value = JSON.parse(raw);
      setName(id);
      setSource(value.source || '');
      setResult('');
    } catch (reason) {
      setResult(String(reason));
    }
  };
  const save = async () => {
    if (!manifest.id) {
      setResult('源码开头的 /*@gorp {...} */ 必须包含合法 id');
      return;
    }
    const existing = enabledMap[name || manifest.id];
    // 不强制 enabled:true：已知旧状态则保留，未知则不下发 enabled 键，由后端沿用文档现值/默认值。
    const payload = existing == null ? { source } : { source, enabled: existing };
    try {
      await onSavePlugin(name || manifest.id, payload);
      setResult('已保存，将在下一轮正文生成时执行 prompt/reply 钩子。');
    } catch (reason) {
      setResult(String(reason));
    }
  };
  const toggleEnabled = async (item: DocumentSummary, next: boolean) => {
    try {
      const updated = await api.pluginSetEnabled(item.id, next);
      const maybe = updated as (DocumentSummary & { enabled?: boolean }) | null | undefined;
      const enabledVal = maybe && typeof maybe.enabled === 'boolean' ? maybe.enabled : next;
      setEnabledMap((current) => ({ ...current, [item.id]: enabledVal }));
      await onReload();
    } catch (reason) {
      setResult(`切换启用状态失败：${String(reason)}`);
    }
  };
  const run = async () => {
    try {
      const out = await api.runPlugin(name || manifest.id || '', 'prompt', { chatId: null, messages: [] }, profileId || undefined);
      setResult(JSON.stringify(out, null, 2));
    } catch (reason) {
      setResult(String(reason));
    }
  };
  const confirmInstallPreview = async (preview: PluginSourcePreview) => {
    const existing = plugins.some((item) => item.id === preview.id);
    const permText = preview.permissions.length ? preview.permissions.join('、') : '无特殊权限';
    const hostText = preview.hosts.length ? `\n可访问域名：${preview.hosts.join('、')}` : '';
    const toolText = preview.tools.length ? `\n提供工具：${preview.tools.join('、')}` : '';
    const cmdText = preview.commands?.length ? `\n注册命令：${preview.commands.map((c) => `/${c}`).join('、')}` : '';
    const ok = await confirm({
      title: `${existing ? '更新' : '安装'}插件「${preview.name}」v${preview.version}`,
      message: `${preview.description || '无描述'}\n\n声明权限：${permText}${hostText}${toolText}${cmdText}`,
      confirmLabel: existing ? '确认更新' : '确认安装',
    });
    if (!ok) return;
    setName(preview.id);
    setSource(preview.source);
    await onSavePlugin(preview.id, { source: preview.source, enabled: true });
    setResult(`已安装插件「${preview.name}」`);
  };
  const importPluginFromFile = async () => {
    if (typeof api.inspectPluginFile !== 'function') return;
    const picked = await pickFile({ multiple: false, filters: [{ name: 'Parink 插件脚本', extensions: ['js'] }] });
    if (typeof picked !== 'string') return;
    setImporting(true);
    try {
      const preview = await api.inspectPluginFile(picked);
      await confirmInstallPreview(preview);
    } catch (reason) {
      setResult(`导入失败：${String(reason)}`);
    } finally {
      setImporting(false);
    }
  };
  const importPluginFromUrl = async () => {
    if (typeof api.inspectPluginUrl !== 'function' || !importUrl.trim()) return;
    setImporting(true);
    try {
      const preview = await api.inspectPluginUrl(importUrl.trim());
      await confirmInstallPreview(preview);
      setImportUrl('');
    } catch (reason) {
      setResult(`下载导入失败：${String(reason)}`);
    } finally {
      setImporting(false);
    }
  };
  const [expandedPluginId, setExpandedPluginId] = useState<string | null>(null);
  const [showImport, setShowImport] = useState(false);
  const [showEditor, setShowEditor] = useState(false);

  return (
    <section className="settings-section two-column plugins-section">
      <div className="settings-form">
        <h3>核心工具开关</h3>
        <label className="switch-row"><strong>记录表工具</strong><Switch label="记录表工具" checked={settings.plugin_sheets !== 'false'} onChange={(checked) => void saveSetting('plugin_sheets', checked ? 'true' : 'false')} /></label>
        <label className="switch-row"><strong>骰子工具</strong><Switch label="骰子工具" checked={settings.plugin_dice !== 'false'} onChange={(checked) => void saveSetting('plugin_dice', checked ? 'true' : 'false')} /></label>
        {plugins.filter((item) => item.id === WEB_SEARCH_PLUGIN_ID).map((item) => {
          const state = enabledMap[item.id];
          const expanded = expandedPluginId === item.id;
          return (
            <div key={item.id} className="plugin-collapsible-card">
              <div className="plugin-collapsible-head">
                <Switch
                  className="prompt-switch"
                  label={`启用 ${item.name}`}
                  checked={state === true}
                  onChange={(checked) => void toggleEnabled(item, checked)}
                />
                <button type="button" className="plugin-collapsible-title" onClick={() => setExpandedPluginId(expanded ? null : item.id)}>
                  <strong>{item.name}</strong>
                  <small>{expanded ? '收起配置' : '展开配置'}</small>
                </button>
                {expanded ? <ChevronDown size={15} className="muted" /> : <ChevronRight size={15} className="muted" />}
              </div>
              {expanded && <WebSearchPluginConfig enabled={state} notify={notify} />}
            </div>
          );
        })}
      </div>
      <div className="settings-form">
        <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
          <h3>扩展插件</h3>
          <div className="tiny-actions">
            <button type="button" className="secondary" onClick={() => setShowImport((v) => !v)}><Plus size={14} />导入插件</button>
            <button type="button" className="secondary" onClick={() => setShowEditor((v) => !v)}>{showEditor ? '收起示例' : '插件示例'}</button>
          </div>
        </div>
        {showImport && (
          <div className="plugin-import-box">
            <div className="button-row">
              <button type="button" className="secondary" disabled={importing} onClick={() => void importPluginFromFile()}>从本地 .js 导入</button>
              <input value={importUrl} onChange={(event) => setImportUrl(event.target.value)} placeholder="https://…/plugin.js" spellCheck={false} />
              <button type="button" className="secondary" disabled={importing || !importUrl.trim()} onClick={() => void importPluginFromUrl()}>{importing ? '下载中…' : '安装'}</button>
            </div>
          </div>
        )}
        <div className="doc-list plugin-list">
          {plugins.filter((item) => item.id !== WEB_SEARCH_PLUGIN_ID).length === 0 ? (
            <div className="plugin-collapsible-card">
              <div className="plugin-collapsible-head">
                <Plug size={16} className="muted" />
                <button type="button" className="plugin-collapsible-title" onClick={() => setShowEditor((v) => !v)}>
                  <strong>示例：自定义提示词钩子插件</strong>
                  <small>点击查看扩展接口与示例脚本（默认未安装任何第三方插件）</small>
                </button>
                {showEditor ? <ChevronDown size={15} className="muted" /> : <ChevronRight size={15} className="muted" />}
              </div>
            </div>
          ) : plugins.filter((item) => item.id !== WEB_SEARCH_PLUGIN_ID).map((item) => {
            const state = enabledMap[item.id];
            const expanded = expandedPluginId === item.id;
            return (
              <div key={item.id} className="plugin-collapsible-card">
                <div className="plugin-collapsible-head">
                  <Switch
                    className="prompt-switch"
                    label={`启用 ${item.name}`}
                    checked={state === true}
                    onChange={(checked) => void toggleEnabled(item, checked)}
                  />
                  <button
                    type="button"
                    className="plugin-collapsible-title"
                    onClick={() => setExpandedPluginId(expanded ? null : item.id)}
                  >
                    <strong>{item.name}</strong>
                    <small>{(isBuiltinPluginId(item.id) ? '内置' : '自定义') + ' · '}{state == null ? '未知' : state ? '已启用' : '已禁用'}</small>
                  </button>
                  <button type="button" className="icon-button" aria-label={`删除 ${item.name}`} onClick={() => void onDeletePlugin(item.id)}><Trash2 size={13} /></button>
                  {expanded ? <ChevronDown size={15} className="muted" /> : <ChevronRight size={15} className="muted" />}
                </div>
                {expanded && (
                  <PluginDetailFold
                    pluginId={item.id}
                    onEditSource={() => { void load(item.id); setShowEditor(true); }}
                    notify={notify}
                  />
                )}
              </div>
            );
          })}
        </div>
        {showEditor && (
          <div className="plugin-editor-fold">
            <label>插件名<input value={name} onChange={(event) => setName(event.target.value)} placeholder="默认取清单 id" /></label>
            <label>插件源码<textarea className="code-input" rows={7} value={source} onChange={(event) => setSource(event.target.value)} spellCheck={false} /></label>
            <p className="muted">清单：{manifest.name || '未识别'} · id={manifest.id || '缺失'} · 权限={manifest.permissions?.join('、') || '无'} · 钩子={manifest.hooks?.join('、') || '无'}</p>
            <div className="button-row"><button className="primary" onClick={() => void save()}><Save size={15} />保存插件</button><button className="secondary" onClick={() => void run()}><Activity size={15} />运行一次</button></div>
          </div>
        )}
        {result && <pre className="code-output">{result}</pre>}
      </div>
    </section>
  );
}

function PluginDetailFold({
  pluginId,
  onEditSource,
  notify,
}: {
  pluginId: string;
  onEditSource: () => void;
  notify: (message: string) => void;
}) {
  const [configBundle, setConfigBundle] = useState<PluginConfigBundle | null>(null);
  const [values, setValues] = useState<Record<string, unknown>>({});
  const [contrib, setContrib] = useState<PluginContributionBundle | null>(null);
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    let alive = true;
    if (typeof api.readPluginConfig === 'function') {
      void api.readPluginConfig(pluginId)
        .then((bundle) => {
          if (!alive) return;
          setConfigBundle(bundle);
          setValues(bundle.values || {});
        })
        .catch(() => undefined);
    }
    if (typeof api.listPluginContributions === 'function') {
      void api.listPluginContributions()
        .then((list) => {
          if (!alive) return;
          setContrib(list.find((item) => item.pluginId === pluginId) ?? null);
        })
        .catch(() => undefined);
    }
    return () => { alive = false; };
  }, [pluginId]);

  const slotEntries: Array<{ key: string; label: string; count: number }> = contrib
    ? [
        { key: 'composerActions', label: '输入框胶囊', count: contrib.contributes.composerActions.length },
        { key: 'composerStrip', label: '输入框状态条', count: contrib.contributes.composerStrip.length },
        { key: 'composerTools', label: '加号工具栏', count: contrib.contributes.composerTools.length },
        { key: 'messageActions', label: '消息菜单项', count: contrib.contributes.messageActions.length },
        { key: 'sessionActions', label: '对话详情操作', count: contrib.contributes.sessionActions.length },
        { key: 'turnNote', label: '楼层尾注', count: contrib.contributes.turnNote.length },
        { key: 'panels', label: '交互面板', count: contrib.contributes.panels.length },
      ].filter((s) => s.count > 0)
    : [];

  const toggleSlot = async (slotKey: string, enabled: boolean) => {
    if (typeof api.setPluginSlotEnabled !== 'function') return;
    try {
      const disabledSlots = await api.setPluginSlotEnabled(pluginId, slotKey, enabled);
      setContrib((cur) => (cur ? { ...cur, disabledSlots } : cur));
    } catch (err) {
      notify(`切换插槽失败：${String(err)}`);
    }
  };

  const saveConfig = async () => {
    if (typeof api.savePluginConfig !== 'function') return;
    setSaving(true);
    try {
      const updated = await api.savePluginConfig(pluginId, values);
      setConfigBundle(updated);
      setValues(updated.values || {});
      notify('插件配置已保存');
    } catch (err) {
      notify(`保存失败：${String(err)}`);
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="plugin-detail-fold">
      {slotEntries.length > 0 && (
        <div className="plugin-slot-switches">
          <small className="muted">界面插槽开关</small>
          {slotEntries.map((slot) => {
            const on = !contrib?.disabledSlots.includes(slot.key);
            return (
              <label key={slot.key} className="switch-row">
                <span>{slot.label}（{slot.count}）</span>
                <Switch
                  label={slot.label}
                  checked={on}
                  onChange={(next) => void toggleSlot(slot.key, next)}
                />
              </label>
            );
          })}
        </div>
      )}
      {configBundle && configBundle.schema.length > 0 && (
        <div className="plugin-config-form">
          <small className="muted">插件配置</small>
          {configBundle.schema.map((field) => {
            const cur = values[field.key];
            if (field.type === 'toggle') {
              return (
                <label key={field.key} className="switch-row">
                  <span>{field.label}</span>
                  <Switch
                    label={field.label}
                    checked={Boolean(cur)}
                    onChange={(next) => setValues((prev) => ({ ...prev, [field.key]: next }))}
                  />
                </label>
              );
            }
            if (field.type === 'select' && field.options?.length) {
              return (
                <label key={field.key}>
                  {field.label}
                  <Select
                    ariaLabel={field.label}
                    value={String(cur ?? field.options[0])}
                    onChange={(next) => setValues((prev) => ({ ...prev, [field.key]: next }))}
                    options={field.options.map((opt) => ({ value: opt, label: opt }))}
                  />
                </label>
              );
            }
            if (field.type === 'number') {
              return (
                <label key={field.key}>
                  {field.label}
                  <input
                    type="number"
                    value={typeof cur === 'number' ? cur : Number(cur ?? 0)}
                    onChange={(e) => setValues((prev) => ({ ...prev, [field.key]: Number(e.target.value) }))}
                  />
                </label>
              );
            }
            if (field.type === 'textarea') {
              return (
                <label key={field.key}>
                  {field.label}
                  <textarea
                    rows={3}
                    value={String(cur ?? '')}
                    onChange={(e) => setValues((prev) => ({ ...prev, [field.key]: e.target.value }))}
                  />
                </label>
              );
            }
            return (
              <label key={field.key}>
                {field.label}
                <input
                  value={String(cur ?? '')}
                  onChange={(e) => setValues((prev) => ({ ...prev, [field.key]: e.target.value }))}
                />
              </label>
            );
          })}
          <button type="button" className="primary" disabled={saving} onClick={() => void saveConfig()}>
            <Save size={14} />{saving ? '保存中…' : '保存配置'}
          </button>
        </div>
      )}
      <div className="button-row">
        <button type="button" className="secondary" onClick={onEditSource}>编辑源码</button>
      </div>
    </div>
  );
}

function WebSearchPluginConfig({ enabled, notify }: { enabled: boolean | null; notify: (message: string) => void }) {
  const [endpoint, setEndpoint] = useState('');
  const [apiKey, setApiKey] = useState('');
  const [maxResults, setMaxResults] = useState('8');
  const [region, setRegion] = useState('zh-CN');
  const [timeoutSecs, setTimeoutSecs] = useState('20');
  const [keyPresent, setKeyPresent] = useState(false);
  const [saving, setSaving] = useState(false);
  const [testing, setTesting] = useState(false);
  const [testResult, setTestResult] = useState('');
  const [testOk, setTestOk] = useState(false);

  const load = useCallback(async () => {
    try {
      const config = await api.webSearchConfig();
      setEndpoint(config.endpoint);
      setMaxResults(String(config.maxResults));
      setRegion(config.region);
      setTimeoutSecs(String(config.timeoutSecs));
      setKeyPresent(config.keyPresent);
    } catch { /* 读取失败时保留空表单默认值 */ }
  }, []);

  useEffect(() => { void load(); }, [load, enabled]);

  const save = async () => {
    setSaving(true);
    setTestResult('');
    try {
      const next = await api.webSearchSaveConfig({
        endpoint: endpoint.trim(),
        maxResults: Number(maxResults),
        region: region.trim(),
        timeoutSecs: Number(timeoutSecs),
        apiKey: apiKey.trim() || undefined,
      });
      setKeyPresent(next.keyPresent);
      setApiKey('');
      notify('联网搜索配置已保存');
    } catch (reason) {
      setTestOk(false);
      setTestResult(String(reason));
    } finally {
      setSaving(false);
    }
  };

  const test = async () => {
    setTesting(true);
    setTestResult('');
    try {
      const message = await api.webSearchTest();
      setTestOk(true);
      setTestResult(message);
    } catch (reason) {
      setTestOk(false);
      setTestResult(String(reason));
    } finally {
      setTesting(false);
    }
  };

  return (
    <div className="web-search-config">
      <label>检索服务地址<input value={endpoint} onChange={(event) => setEndpoint(event.target.value)} placeholder="留空使用内置 DuckDuckGo 检索" /></label>
      <label>API Key<input type="password" value={apiKey} onChange={(event) => setApiKey(event.target.value)} placeholder={keyPresent ? '已保存 Key；留空不改动' : '留空不保存 Key'} /></label>
      <div className="form-grid two">
        <label>结果条数上限<Stepper min={1} max={10} step={1} unit="条" ariaLabel="结果条数上限" value={Number(maxResults) || 5} onChange={(val) => setMaxResults(String(val))} /></label>
        <label>语言 / 区域<input value={region} onChange={(event) => setRegion(event.target.value)} placeholder="zh-CN" /></label>
      </div>
      <label>超时（秒）<Stepper min={3} max={60} step={3} unit="秒" ariaLabel="超时（秒）" value={Number(timeoutSecs) || 12} onChange={(val) => setTimeoutSecs(String(val))} /></label>
      <div className="button-row">
        <button className="primary" disabled={saving || testing} onClick={() => void save()}><Save size={15} />保存配置</button>
        <button className="secondary" disabled={saving || testing} onClick={() => void test()}><Activity size={15} />测试连接</button>
      </div>
      {testResult && <p className={testOk ? 'muted' : 'error-banner'}>{testResult}</p>}
    </div>
  );
}
