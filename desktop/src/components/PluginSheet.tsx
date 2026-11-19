import { useCallback, useEffect, useState } from 'react';
import { LoaderCircle, X } from './icons';
import { api } from '../lib/api';
import type { DocumentSummary, PanelNode } from '../types';
import { Select } from './Select';
import { Switch } from './Switch';

interface Props {
  open: boolean;
  chatId: string | null;
  profileId: string;
  plugins: DocumentSummary[];
  onClose: () => void;
}

export function PluginSheet({ open, chatId, profileId, plugins, onClose }: Props) {
  const [selectedId, setSelectedId] = useState<string>(plugins[0]?.id ?? '');
  const [nodes, setNodes] = useState<PanelNode[]>([]);
  const [values, setValues] = useState<Record<string, unknown>>({});
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    if (!plugins.some((item) => item.id === selectedId)) {
      setSelectedId(plugins[0]?.id ?? '');
    }
  }, [plugins, selectedId]);

  const invokePanel = useCallback(
    async (pluginId: string, action: string | null, currentValues: Record<string, unknown>) => {
      if (!pluginId || typeof api.runPluginPanel !== 'function') return;
      setBusy(true);
      setError('');
      try {
        const nextNodes = await api.runPluginPanel(
          pluginId,
          chatId,
          action,
          currentValues,
          profileId || undefined,
        );
        setNodes(nextNodes);
      } catch (reason) {
        setError(String(reason));
      } finally {
        setBusy(false);
      }
    },
    [chatId, profileId],
  );

  useEffect(() => {
    if (!open || !selectedId) return;
    setValues({});
    setNodes([]);
    void invokePanel(selectedId, null, {});
  }, [open, selectedId, invokePanel]);

  if (!open) return null;

  const setFieldValue = (id: string, val: unknown) => {
    setValues((current) => ({ ...current, [id]: val }));
  };

  return (
    <div className="modal-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
      <section className="modal-dialog plugin-sheet-dialog" role="dialog" aria-modal="true" aria-label="插件面板">
        <header className="modal-header">
          <div>
            <h2>插件面板</h2>
            <small>与已启用的 UI 插件实时交互</small>
          </div>
          <button className="icon-button" aria-label="关闭插件面板" onClick={onClose}><X size={16} /></button>
        </header>
        {plugins.length > 1 && (
          <div className="plugin-sheet-tabs">
            {plugins.map((item) => (
              <button
                key={item.id}
                type="button"
                className={selectedId === item.id ? 'active' : 'secondary'}
                onClick={() => setSelectedId(item.id)}
              >
                {item.name}
              </button>
            ))}
          </div>
        )}
        <div className="plugin-sheet-body">
          {busy && (
            <div className="plugin-sheet-busy">
              <LoaderCircle size={14} className="spin" />
              <span>运行中…</span>
            </div>
          )}
          {error && <p className="error-banner">{error}</p>}
          {!busy && !error && nodes.length === 0 && (
            <p className="muted small">当前插件暂无面板内容。</p>
          )}
          {nodes.map((node, index) => (
            <PanelNodeView
              key={`${node.type}-${index}`}
              node={node}
              busy={busy}
              values={values}
              onChange={setFieldValue}
              onAction={(actionId) => void invokePanel(selectedId, actionId, values)}
            />
          ))}
        </div>
      </section>
    </div>
  );
}

function PanelNodeView({
  node,
  busy,
  values,
  onChange,
  onAction,
}: {
  node: PanelNode;
  busy: boolean;
  values: Record<string, unknown>;
  onChange: (id: string, value: unknown) => void;
  onAction: (actionId: string) => void;
}) {
  switch (node.type) {
    case 'text': {
      const cls = node.style === 'title' ? 'plugin-node-title' : node.style === 'caption' ? 'muted small' : 'plugin-node-body';
      return <p className={cls}>{node.text}</p>;
    }
    case 'button':
      return (
        <button type="button" className="secondary" disabled={busy} onClick={() => onAction(node.id)}>
          {node.label}
        </button>
      );
    case 'input': {
      const val = typeof values[node.id] === 'string' ? (values[node.id] as string) : node.value;
      return (
        <label className="plugin-node-field">
          {node.label && <span>{node.label}</span>}
          {node.lines > 1 ? (
            <textarea
              rows={node.lines}
              value={val}
              onChange={(event) => onChange(node.id, event.target.value)}
            />
          ) : (
            <input
              value={val}
              onChange={(event) => onChange(node.id, event.target.value)}
            />
          )}
        </label>
      );
    }
    case 'toggle': {
      const checked = typeof values[node.id] === 'boolean' ? (values[node.id] as boolean) : node.value;
      return (
        <label className="switch-row plugin-node-toggle">
          <span>{node.label || node.id}</span>
          <Switch label={node.label || node.id} checked={checked} onChange={(next) => onChange(node.id, next)} />
        </label>
      );
    }
    case 'select': {
      const current = typeof values[node.id] === 'string' ? (values[node.id] as string) : node.value;
      return (
        <label className="plugin-node-field">
          {node.label && <span>{node.label}</span>}
          <Select
            ariaLabel={node.label || node.id}
            value={current}
            onChange={(next) => onChange(node.id, next)}
            options={node.options.map((opt) => ({ value: opt, label: opt }))}
          />
        </label>
      );
    }
    case 'row':
      return (
        <div className="plugin-node-row">
          {node.children.map((child, idx) => (
            <PanelNodeView
              key={`${child.type}-${idx}`}
              node={child}
              busy={busy}
              values={values}
              onChange={onChange}
              onAction={onAction}
            />
          ))}
        </div>
      );
    case 'column':
      return (
        <div className="plugin-node-col">
          {node.children.map((child, idx) => (
            <PanelNodeView
              key={`${child.type}-${idx}`}
              node={child}
              busy={busy}
              values={values}
              onChange={onChange}
              onAction={onAction}
            />
          ))}
        </div>
      );
    case 'divider':
      return <hr className="plugin-node-divider" />;
  }
}
