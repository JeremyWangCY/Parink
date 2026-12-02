import { useEffect, useId, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { api } from '../lib/api';
import { BookOpen, LoaderCircle } from './icons';
import { Switch } from './Switch';

/**
 * 对话内「导出小说 EPUB」面板：把属于某次导出的参数（章节划分、封面与插图、图片压缩）
 * 收在一次导出的入口里，用户在导出动作处就能改完，不用回设置中心找。
 *
 * 压缩开关读写设置键 `epub_compress_images`（导出命令在导出时读取它）：
 * 「保留路线选择」读写 `epub_keep_choices`，同一套回读判据。
 * - 切换即时落库，点「取消」不回滚，所以面板每次打开显示的就是当前生效值；
 * - 读不到该键（旧库 / 从没改过）时按后端 `unwrap_or(true)` 的默认值显示为「开」。
 * 因此面板里显示的取值 = 下一次导出实际用的取值，不存在看不见的隐性默认。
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
  const [keepChoices, setKeepChoices] = useState(true);
  const cancelRef = useRef<HTMLButtonElement>(null);
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;

  useEffect(() => {
    if (!open) return;
    let live = true;
    void api.settingsBundle()
      .then((bundle) => {
        // 与后端 `setting("epub_compress_images").map(|v| v.trim() != "false").unwrap_or(true)` 同一判据：缺键＝开。
        if (live) setCompress((bundle.epub_compress_images ?? '').trim() !== 'false');
        if (live) setKeepChoices((bundle.epub_keep_choices ?? '').trim() !== 'false');
      })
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
  const toggleKeepChoices = (next: boolean) => {
    setKeepChoices(next);
    void api.settingSet('epub_keep_choices', next ? 'true' : 'false').catch(() => undefined);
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
          <label className="switch-row"><span><strong>压缩图片</strong><small>去除 PNG 元数据并压缩体积</small></span><Switch label="EPUB 导出压缩图片" checked={compress} onChange={toggleCompress} /></label>
          <label className="switch-row"><span><strong>保留选项与判定</strong><small>每层正文后附候选行动、本轮所选与检定结果</small></span><Switch label="EPUB 导出保留选项与判定" checked={keepChoices} onChange={toggleKeepChoices} /></label>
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
