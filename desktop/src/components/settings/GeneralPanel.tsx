import { useCallback, useEffect, useState } from 'react';
import { KeyRound, RefreshCw } from '../icons';
import { api } from '../../lib/api';
import { watchTheme } from '../../lib/theme';
import type { ModelProfile, RollbackSnapshotSummary } from '../../types';
import { Select } from '../Select';
import { Segmented } from '../Segmented';
import { Stepper } from '../Stepper';
import { Switch } from '../Switch';
import { useConfirm } from '../ConfirmDialog';
import { parseMedia } from './shared';

export function GeneralPanel({
  settings,
  saveSetting,
  profiles,
  profileId,
  onProfileChange,
  onOpenModels,
  chatId,
  onChatRestored,
  notify,
}: {
  settings: Record<string, string>;
  saveSetting: (key: string, value: string | null) => Promise<void>;
  profiles: ModelProfile[];
  profileId: string;
  onProfileChange: (id: string) => void;
  onOpenModels: () => void;
  chatId: string | null;
  onChatRestored?: () => void;
  notify: (message: string) => void;
}) {
  const confirm = useConfirm();
  const ttsServices = parseMedia(settings.tts_services);
  const [snapshots, setSnapshots] = useState<RollbackSnapshotSummary[]>([]);
  const [restoringId, setRestoringId] = useState<string | null>(null);
  const refreshSnapshots = useCallback(() => {
    if (!chatId || typeof api.listRollbackSnapshots !== 'function') {
      setSnapshots([]);
      return;
    }
    void api.listRollbackSnapshots(chatId)
      .then((list) => setSnapshots(Array.isArray(list) ? list : []))
      .catch(() => setSnapshots([]));
  }, [chatId]);
  useEffect(() => { refreshSnapshots(); }, [refreshSnapshots]);
  const restore = async (snap: RollbackSnapshotSummary) => {
    if (!chatId) return;
    const ok = await confirm({
      title: '恢复回溯前状态',
      message: `将恢复至回溯前的 ${snap.beforeMessageCount} 条消息与对应表格快照（覆盖当前状态）。是否继续？`,
      confirmLabel: '确认恢复',
    });
    if (!ok) return;
    setRestoringId(snap.id);
    try {
      const count = await api.restoreRollbackSnapshot(chatId, snap.id);
      notify(`已恢复回溯前状态（${count} 条消息与表格快照）`);
      refreshSnapshots();
      onChatRestored?.();
    } catch (reason) {
      notify(`恢复失败：${String(reason)}`);
    } finally {
      setRestoringId(null);
    }
  };
  return (
    <section className="settings-section two-column">
      <div className="settings-form">
        <div className="unified-route-bar">
          <span><strong>模型与服务</strong></span>
          <button type="button" className="secondary" onClick={onOpenModels}><KeyRound size={14} />管理模型与 Key →</button>
        </div>
        <label>默认对话模型<Select value={profileId} ariaLabel="默认对话模型" onChange={(next) => { onProfileChange(next); void saveSetting('default_profile_id', next || null); }} options={[
          { value: '', label: '未配置' },
          ...profiles.map((item) => ({ value: item.id, label: `${item.serviceName ? `${item.serviceName} · ` : ''}${item.model || item.name}` })),
        ]} /></label>
        {ttsServices.length > 0 && <label>默认语音服务<Select value={settings.tts_service_id ?? ttsServices[0]?.id ?? ''} ariaLabel="默认语音服务" onChange={(next) => void saveSetting('tts_service_id', next || null)} options={ttsServices.map((service) => ({ value: service.id, label: `${service.name} · ${service.model}` }))} /></label>}
        <label className="switch-row"><span><strong>导出 EPUB 压缩图片</strong><small>默认开启：去除 PNG 元数据并压缩体积</small></span><Switch label="导出 EPUB 压缩图片" checked={settings.epub_compress_images !== 'false'} onChange={(checked) => void saveSetting('epub_compress_images', checked ? 'true' : 'false')} /></label>
        <label>主题<Segmented value={settings.theme ?? 'light'} ariaLabel="主题" onChange={(val) => { const mode = val as 'dark' | 'light' | 'system'; watchTheme(mode); void saveSetting('theme', mode); }} options={[
          { value: 'light', label: '纸韵浅色' },
          { value: 'dark', label: '松墨深色' },
          { value: 'system', label: '跟随系统' },
        ]} /></label>
        <div className="form-grid two">
          <label>正文字号<Stepper min={12} max={24} step={1} unit="px" ariaLabel="正文字号" value={Number(settings.reading_font_size ?? 16) || 16} onChange={(val) => void saveSetting('reading_font_size', String(val))} /></label>
          <label>行高<Stepper min={1.2} max={2.4} step={0.1} ariaLabel="行高" value={Number(settings.reading_line_height ?? 1.7) || 1.7} onChange={(val) => void saveSetting('reading_line_height', val.toFixed(1))} /></label>
        </div>
      </div>
      <div className="settings-form">
        <label className="switch-row"><strong>宋体 / 衬线字体</strong><Switch label="宋体 / 衬线字体" checked={settings.reading_serif === 'true'} onChange={(checked) => void saveSetting('reading_serif', checked ? 'true' : 'false')} /></label>
        <label className="switch-row"><strong>流式输出</strong><Switch label="流式输出" checked={settings.streaming !== 'false'} onChange={(checked) => void saveSetting('streaming', checked ? 'true' : 'false')} /></label>
        <label className="switch-row"><strong>发送时自动滚动到底部</strong><Switch label="发送时自动滚动到底部" checked={settings.auto_scroll !== 'false'} onChange={(checked) => void saveSetting('auto_scroll', checked ? 'true' : 'false')} /></label>
        <label className="switch-row"><strong>MVU 变量</strong><Switch label="MVU 变量" checked={settings.mvu_enabled !== 'false'} onChange={(checked) => void saveSetting('mvu_enabled', checked ? 'true' : 'false')} /></label>
        <label className="switch-row"><strong>记录表</strong><Switch label="记录表" checked={settings.table_enabled !== 'false'} onChange={(checked) => void saveSetting('table_enabled', checked ? 'true' : 'false')} /></label>
        <label className="switch-row"><strong>显示掷骰结果</strong><Switch label="显示掷骰结果" checked={settings.show_dice_outcome !== 'false'} onChange={(checked) => void saveSetting('show_dice_outcome', checked ? 'true' : 'false')} /></label>
        {chatId && (
          <div className="diagnostic-card" style={{ marginTop: 8 }}>
            <h4>回溯恢复（最多 3 次）</h4>
            {snapshots.length === 0 ? (
              <p className="muted small">当前对话暂无回溯记录</p>
            ) : (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
                {snapshots.map((snap) => (
                  <div key={snap.id} style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8, padding: '6px 8px', borderRadius: 8, background: 'var(--bg-subtle, rgba(0,0,0,0.03))' }}>
                    <div style={{ minWidth: 0, flex: 1 }}>
                      <div style={{ fontSize: 12, fontWeight: 600 }}>
                        回溯至 #{snap.keepThroughSeq}（原 {snap.beforeMessageCount} → {snap.afterMessageCount} 条）
                      </div>
                      <div className="muted small" style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                        {new Date(snap.createdAt).toLocaleTimeString()} · {snap.preview || '无预览'}
                      </div>
                    </div>
                    <button type="button" className="secondary" disabled={restoringId === snap.id} onClick={() => void restore(snap)}>
                      <RefreshCw size={12} className={restoringId === snap.id ? 'spin' : undefined} />恢复
                    </button>
                  </div>
                ))}
              </div>
            )}
          </div>
        )}
      </div>
    </section>
  );
}
