import { useState } from 'react';
import { save as saveDialog } from '@tauri-apps/plugin-dialog';
import { Download, LoaderCircle } from './icons';
import { useConfirm } from './ConfirmDialog';
import { api } from '../lib/api';
import type { ExportSelection } from '../types';

const OPTIONS: { key: keyof ExportSelection; label: string; description: string }[] = [
  { key: 'settings', label: '设置', description: '全局设置、预设、记录表模板、文风与插件等配置类文档。' },
  { key: 'texts', label: '文本 / 对话', description: '对话与消息、记忆纪要、剧情 / 评审 / 掷骰等文本文档。' },
  { key: 'illustrations', label: '插图', description: '插图目录、图库图片与图库索引。' },
  { key: 'api', label: 'API 配置', description: '模型服务参数；不含明文 Key，Key 留在系统凭据库。' },
  { key: 'cards', label: '角色卡', description: '角色卡与封面（含旧版卡级设置）。' },
];

export function ExportPanel({ notify }: { notify: (message: string) => void }) {
  const confirm = useConfirm();
  const [selection, setSelection] = useState<ExportSelection>({
    settings: false, texts: false, illustrations: false, api: false, cards: false,
  });
  const [busy, setBusy] = useState(false);
  const anySelected = OPTIONS.some(({ key }) => selection[key]);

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
      defaultPath: `GoRP-export-${stamp}.zip`,
      filters: [{ name: 'GoRP 选择性备份', extensions: ['zip'] }],
    });
    if (!path) return;
    setBusy(true);
    try {
      const report = await api.exportSelectedBundle(selection, path);
      notify(`选择性导出完成：${report.entries} 个条目，共 ${(report.bytes / 1024).toFixed(1)} KB`);
    } catch (reason) {
      notify(`导出失败：${String(reason)}`);
    } finally {
      setBusy(false);
    }
  };

  return <div className="settings-form">
    <h3>选择性导出</h3>
    {OPTIONS.map(({ key, label, description }) => (
      <label key={key} className="check-pick-row">
        <span><strong>{label}</strong><small>{description}</small></span>
        <input type="checkbox" checked={selection[key]} onChange={(event) => toggle(key, event.target.checked)} />
      </label>
    ))}
    <div className="backup-actions">
      <button onClick={() => void exportSelected()} disabled={!anySelected || busy}>
        {busy ? <LoaderCircle size={14} className="spin" /> : <Download size={14} />}
        {busy ? '导出中…' : '导出所选内容'}
      </button>
    </div>
  </div>;
}
