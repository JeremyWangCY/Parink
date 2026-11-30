import { useState } from 'react';
import { save as saveDialog } from '@tauri-apps/plugin-dialog';
import { Download, LoaderCircle } from './icons';
import { useConfirm } from './ConfirmDialog';
import { MultiSelect } from './MultiSelect';
import { api } from '../lib/api';
import type { ExportSelection } from '../types';

const OPTIONS: { key: keyof ExportSelection; label: string; description: string }[] = [
  { key: 'settings', label: '设置', description: '全局设置、预设、记录表模板、文风与插件等配置类文档。' },
  { key: 'texts', label: '文本 / 对话', description: '对话与消息、记忆纪要、剧情 / 评审 / 掷骰等文本文档。' },
  { key: 'illustrations', label: '插图', description: '插图目录、图库图片与图库索引。' },
  { key: 'api', label: 'API 配置', description: '模型服务地址与参数配置。' },
  { key: 'cards', label: '角色卡', description: '角色卡与封面（含旧版卡级设置）。' },
];

export function ExportPanel({
  notify,
  embedded = false,
  onBusyChange,
}: {
  notify: (message: string) => void;
  embedded?: boolean;
  onBusyChange?: (busy: boolean) => void;
}) {
  const confirm = useConfirm();
  const [selection, setSelection] = useState<ExportSelection>({
    settings: false, texts: false, illustrations: false, api: false, cards: false,
  });
  const [busy, setBusy] = useState(false);
  const anySelected = OPTIONS.some(({ key }) => selection[key]);

  const setExportBusy = (next: boolean) => {
    setBusy(next);
    onBusyChange?.(next);
  };

  const toggle = (key: keyof ExportSelection, checked: boolean) =>
    setSelection((prev) => ({ ...prev, [key]: checked }));

  const exportSelected = async () => {
    if (!anySelected || busy) return;
    const confirmed = await confirm({
      title: '导出所选内容',
      message: '将按勾选分类导出 .zip 备份包，继续？',
      confirmLabel: '继续导出',
      tone: 'default',
    });
    if (!confirmed) return;
    const stamp = new Date().toISOString().replace(/[:.]/g, '-');
    const path = await saveDialog({
      defaultPath: `Parink-export-${stamp}.zip`,
      filters: [{ name: 'Parink 选择性备份', extensions: ['zip'] }],
    });
    if (!path) return;
    setExportBusy(true);
    try {
      const report = await api.exportSelectedBundle(selection, path);
      notify(`选择性导出完成：${report.entries} 个条目，共 ${(report.bytes / 1024).toFixed(1)} KB`);
    } catch (reason) {
      notify(`导出失败：${String(reason)}`);
    } finally {
      setExportBusy(false);
    }
  };

  const selectedKeys = OPTIONS.filter(({ key }) => selection[key]).map(({ key }) => key);

  if (embedded) {
    return <>
      <h4 style={{ margin: '12px 0 6px' }}>选择性导出</h4>
      <MultiSelect
        ariaLabel="选择性导出分类"
        values={selectedKeys}
        options={OPTIONS.map(({ key, label, description }) => ({
          value: key,
          label,
          description,
        }))}
        onChange={(_nextValues, changedKey, checked) => toggle(changedKey as keyof ExportSelection, checked)}
      />
      <div className="backup-actions" style={{ marginTop: 10 }}>
        <button onClick={() => void exportSelected()} disabled={!anySelected || busy}>
          {busy ? <LoaderCircle size={14} className="spin" /> : <Download size={14} />}
          {busy ? '导出中…' : '导出所选内容'}
        </button>
      </div>
    </>;
  }

  return <div className="settings-form">
    <h3>选择性导出</h3>
    <MultiSelect
      ariaLabel="选择性导出分类"
      values={selectedKeys}
      options={OPTIONS.map(({ key, label, description }) => ({
        value: key,
        label,
        description,
      }))}
      onChange={(_nextValues, changedKey, checked) => toggle(changedKey as keyof ExportSelection, checked)}
    />
    <div className="backup-actions">
      <button onClick={() => void exportSelected()} disabled={!anySelected || busy}>
        {busy ? <LoaderCircle size={14} className="spin" /> : <Download size={14} />}
        {busy ? '导出中…' : '导出所选内容'}
      </button>
    </div>
  </div>;
}
