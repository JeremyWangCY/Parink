import { createContext, useCallback, useContext, useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { AlertTriangle } from './icons';
import { useBackHandler } from '../lib/backStack';

export interface ConfirmOptions {
  title?: string;
  message: string;
  confirmLabel?: string;
  cancelLabel?: string;
  tone?: 'danger' | 'default';
}

interface ConfirmDialogProps extends ConfirmOptions {
  open: boolean;
  onConfirm: () => void;
  onCancel: () => void;
}

/** 统一应用内确认弹窗：默认聚焦取消，Escape / 点击遮罩均安全取消。 */
export function ConfirmDialog({
  open,
  title,
  message,
  confirmLabel,
  cancelLabel = '取消',
  tone = 'danger',
  onConfirm,
  onCancel,
}: ConfirmDialogProps) {
  const titleId = useId();
  const descId = useId();
  const cancelRef = useRef<HTMLButtonElement>(null);
  const confirmRef = useRef<HTMLButtonElement>(null);
  const previousFocusRef = useRef<HTMLElement | null>(null);
  const onCancelRef = useRef(onCancel);
  onCancelRef.current = onCancel;
  useBackHandler(open, () => onCancelRef.current());

  useEffect(() => {
    if (!open) return;
    previousFocusRef.current = typeof document !== 'undefined' ? (document.activeElement as HTMLElement | null) : null;
    cancelRef.current?.focus();
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        event.stopPropagation();
        onCancelRef.current();
      } else if (event.key === 'Tab') {
        const active = document.activeElement;
        if (event.shiftKey) {
          if (active === cancelRef.current) {
            event.preventDefault();
            confirmRef.current?.focus();
          } else if (active === confirmRef.current) {
            event.preventDefault();
            cancelRef.current?.focus();
          }
        } else {
          if (active === confirmRef.current) {
            event.preventDefault();
            cancelRef.current?.focus();
          } else if (active === cancelRef.current) {
            event.preventDefault();
            confirmRef.current?.focus();
          }
        }
      }
    };
    window.addEventListener('keydown', onKeyDown, true);
    return () => {
      window.removeEventListener('keydown', onKeyDown, true);
      previousFocusRef.current?.focus?.();
    };
  }, [open]);

  if (!open) return null;

  const heading = title ?? (tone === 'danger' ? '确认删除或覆盖' : '确认操作');
  const confirmText = confirmLabel ?? (tone === 'danger' ? '确认删除' : '继续');

  const node = (
    <div
      className="confirm-backdrop"
      onMouseDown={(event) => {
        if (event.target === event.currentTarget) onCancel();
      }}
    >
      <section
        className={`confirm-dialog ${tone}`}
        role="alertdialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={descId}
      >
        <header className="confirm-header">
          {tone === 'danger' && <span className="confirm-icon" aria-hidden="true"><AlertTriangle size={18} /></span>}
          <h2 id={titleId}>{heading}</h2>
        </header>
        <p id={descId} className="confirm-message">{message}</p>
        <footer className="confirm-actions">
          <button
            ref={cancelRef}
            type="button"
            className="secondary confirm-cancel"
            data-default-action="cancel"
            onClick={onCancel}
          >
            {cancelLabel}
          </button>
          <button
            ref={confirmRef}
            type="button"
            className={tone === 'danger' ? 'confirm-danger' : 'primary'}
            onClick={onConfirm}
          >
            {confirmText}
          </button>
        </footer>
      </section>
    </div>
  );

  if (typeof document !== 'undefined' && document.body) {
    return createPortal(node, document.body);
  }
  return node;
}

type ConfirmFn = (options: ConfirmOptions) => Promise<boolean>;

const ConfirmContext = createContext<ConfirmFn | null>(null);

interface PendingConfirm extends ConfirmOptions {
  resolve: (value: boolean) => void;
}

export function ConfirmProvider({ children }: { children: ReactNode }) {
  const [pending, setPending] = useState<PendingConfirm | null>(null);
  const pendingRef = useRef<PendingConfirm | null>(null);
  pendingRef.current = pending;

  const confirm = useCallback<ConfirmFn>((options) => {
    return new Promise<boolean>((resolve) => {
      if (pendingRef.current) {
        pendingRef.current.resolve(false);
      }
      setPending({ ...options, resolve });
    });
  }, []);

  useEffect(() => () => {
    pendingRef.current?.resolve(false);
  }, []);

  const settle = useCallback((accepted: boolean) => {
    const current = pendingRef.current;
    if (!current) return;
    pendingRef.current = null;
    setPending(null);
    current.resolve(accepted);
  }, []);

  return (
    <ConfirmContext.Provider value={confirm}>
      {children}
      <ConfirmDialog
        open={Boolean(pending)}
        title={pending?.title}
        message={pending?.message ?? ''}
        confirmLabel={pending?.confirmLabel}
        cancelLabel={pending?.cancelLabel}
        tone={pending?.tone ?? 'danger'}
        onConfirm={() => settle(true)}
        onCancel={() => settle(false)}
      />
    </ConfirmContext.Provider>
  );
}

export function useOptionalConfirm(): ConfirmFn | null {
  return useContext(ConfirmContext);
}

export function useConfirm(): ConfirmFn {
  const ctx = useContext(ConfirmContext);
  if (!ctx) {
    throw new Error('useConfirm must be used inside ConfirmProvider');
  }
  return ctx;
}
