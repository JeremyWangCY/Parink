import { useEffect, useId, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { api } from '../lib/api';
import { BookOpen, LoaderCircle } from './icons';
import { Switch } from './Switch';

/**
 * 对话内「导出小说 EPUB」面板：把属于某次导出的参数（章节划分、封面与插图、图片压缩）
 * 收在一次导出的入口里，用户在导出动作处就能改完，不用回设置中心找。
 *
 * `epub_compress_images` 目前由导出命令在导出时读取（全局键），因此这里的改动即时落库，
 * 并成为下一次导出的默认值；导出产物按点击导出时的取值生成。
 */
export function NovelExportDialog({
  open,
  chatTitle,
  busy,
  onClose,
  onExport,
}: {
  open: boolean;
  chatTitle: string;
  busy: boolean;
  onClose: () => void;
  onExport: () => void;
}) {
  const titleId = useId();
  const [compress, setCompress] = useState(true);
  const cancelRef = useRef<HTMLButtonElement>(null);
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;

  useEffect(() => {
    if (!open) return;
    let live = true;
    void api.settingsBundle()
      .then((bundle) => { if (live) setCompress(bundle.epub_compress_images !== 'false'); })
      .catch(() => undefined);
    cancelRef.current?.focus();
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        event.stopPropagation();
        onCloseRef.current();
      }
    };
    window.addEventListener('keydown', onKeyDown, true);
    return () => {
      live = false;
      window.removeEventListener('keydown', onKeyDown, true);
    };
  }, [open]);

  const toggleCompress = (next: boolean) => {
    setCompress(next);
    void api.settingSet('epub_compress_images', next ? 'true' : 'false').catch(() => undefined);
  };

  if (!open) return null;

  const node = (
    <div className="confirm-backdrop" onMouseDown={(event) => { if (event.target === event.currentTarget) onClose(); }}>
      <section className="novel-export-dialog" role="dialog" aria-modal="true" aria-labelledby={titleId}>
        <header className="confirm-header">
          <h2 id={titleId}>导出小说 EPUB</h2>
        </header>
        <p className="novel-export-source">{chatTitle}</p>
        <div className="novel-export-rows">
          <div className="novel-export-row"><span>章节划分</span><b>按纪要表分章，无纪要约 4500 字/章</b></div>
          <div className="novel-export-row"><span>封面与插图</span><b>角色卡封面与本对话插图内嵌</b></div>
          <label className="switch-row"><span><strong>压缩图片</strong><small>去除 PNG 元数据并重压缩，默认开启</small></span><Switch label="EPUB 导出压缩图片" checked={compress} onChange={toggleCompress} /></label>
        </div>
        <footer className="confirm-actions">
          <button ref={cancelRef} type="button" className="secondary" onClick={onClose}>取消</button>
          <button type="button" className="primary" disabled={busy} onClick={onExport}>
            {busy ? <LoaderCircle size={14} className="spin" /> : <BookOpen size={14} />}
            {busy ? '导出中…' : '导出'}
          </button>
        </footer>
      </section>
    </div>
  );

  if (typeof document !== 'undefined' && document.body) return createPortal(node, document.body);
  return node;
}
