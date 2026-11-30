import { useState } from 'react';
import { open as pickFile, save as saveDialog } from '@tauri-apps/plugin-dialog';
import { RefreshCw, Save } from '../icons';
import { api } from '../../lib/api';
import { ExportPanel } from '../ExportPanel';
import { useConfirm } from '../ConfirmDialog';

export function BackupPanel({ notify }: { notify: (message: string) => void }) {
  const confirm = useConfirm();
  const [operation, setOperation] = useState<'export' | 'restore' | null>(null);
  const [selectiveBusy, setSelectiveBusy] = useState(false);
  const locked = operation !== null || selectiveBusy;
  const exportBackup = async () => {
    setOperation('export');
    try {
      const path = await saveDialog({ defaultPath: `Parink-${new Date().toISOString().slice(0, 10)}.zip`, filters: [{ name: 'Parink 全量备份（Windows / Android 通用）', extensions: ['zip'] }] });
      if (!path) return;
      const bytes = await api.exportBackup(path);
      notify(`全量备份已导出（${(bytes / 1024).toFixed(1)} KB），包含角色卡、对话、插图与配置，不含 API 密钥`);
    } catch (reason) {
      notify(`备份失败：${String(reason)}`);
    } finally {
      setOperation(null);
    }
  };
  const restoreBackup = async () => {
    setOperation('restore');
    let applying = false;
    let reloading = false;
    try {
      const path = await pickFile({ multiple: false, filters: [{ name: 'Parink 备份', extensions: ['zip', 'parinkbackup', 'gorpbackup'] }] });
      if (!path) return;
      const preview = await api.inspectBackup(path);
      const { selection } = preview;
      const categories = { cards: '角色卡', texts: '对话与记忆', illustrations: '插图', settings: '应用设置与预设', api: '模型配置' } as const;
      const keys = Object.keys(categories) as (keyof typeof categories)[];
      const selected = keys.filter((key) => selection?.[key]).map((key) => categories[key]);
      const unchanged = keys.filter((key) => !selection?.[key]).map((key) => categories[key]);
      const contents = `包含 ${preview.cards} 张角色卡、${preview.chats} 个对话、${preview.messages} 条消息。`;
      const impact = selection
        ? `导入：${selected.join('、') || '无'}。同标识的条目可能被覆盖；${selection.texts ? `其中 ${preview.replacedChats} 个已有对话的消息将整段替换。` : ''}${unchanged.length ? `不导入：${unchanged.join('、')}。` : ''}`
        : '全量恢复将替换现有角色卡、对话和应用配置；当前数据不会合并进备份。';
      if (!(await confirm({ title: selection ? '导入分项备份' : '恢复全量备份', message: `${contents} ${impact}`, confirmLabel: '确认恢复', tone: 'danger' }))) return;
      applying = true;
      await api.restoreBackup(path);
      notify('恢复完成（旧数据已备份至 rollback 目录），正在重新载入…');
      reloading = true;
      setTimeout(() => window.location.reload(), 900);
    } catch (reason) {
      notify(`${applying ? '恢复失败' : '无法读取备份'}：${String(reason)}`);
    } finally {
      if (!reloading) setOperation(null);
    }
  };
  return <section className="settings-section backup-section">
    <div className="settings-form">
      <h3>本地备份</h3>
      <div className="backup-actions">
        <button disabled={locked} onClick={() => void exportBackup()}><Save size={14} />{operation === 'export' ? '正在导出…' : '导出全量备份'}</button>
        <button disabled={locked} onClick={() => void restoreBackup()}><RefreshCw size={14} className={operation === 'restore' ? 'spin' : undefined} />{operation === 'restore' ? '处理备份中…' : '导入并恢复（全量/分项）'}</button>
      </div>
      <fieldset disabled={operation !== null} className="backup-export-options"><ExportPanel notify={notify} embedded onBusyChange={setSelectiveBusy} /></fieldset>
    </div>
  </section>;
}
