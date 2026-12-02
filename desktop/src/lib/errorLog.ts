/**
 * 全局错误留痕（走查 P2-5：出现过 1 次没有 stack 的 TypeError）。
 *
 * 目的不是上报，而是让下一次偶发错误在控制台和 `recentErrors()` 里留下 message + stack，
 * 走查时能直接定位到文件和行号，不用再靠"没复现"收场。
 */

export type ErrorRecord = {
  message: string;
  stack?: string;
  at: string;
  source: 'error' | 'rejection';
};

const LIMIT = 20;
const buffer: ErrorRecord[] = [];

function describe(value: unknown): { message: string; stack?: string } {
  if (value instanceof Error) return { message: value.message, stack: value.stack };
  if (typeof value === 'string') return { message: value };
  try {
    return { message: JSON.stringify(value) };
  } catch {
    return { message: String(value) };
  }
}

export function recordError(value: unknown, source: ErrorRecord['source']): ErrorRecord {
  const { message, stack } = describe(value);
  const record: ErrorRecord = { message, stack, at: new Date().toISOString(), source };
  buffer.push(record);
  if (buffer.length > LIMIT) buffer.shift();
  console.error(`[parink] 未捕获${source === 'rejection' ? ' Promise 拒绝' : '错误'}：${message}`, stack ?? value);
  return record;
}

export function recentErrors(): readonly ErrorRecord[] {
  return [...buffer];
}

export function clearErrors(): void {
  buffer.length = 0;
}

/** 挂上 window 级监听，返回卸载函数。 */
export function installErrorLogging(target: Pick<Window, 'addEventListener' | 'removeEventListener'> = window): () => void {
  const onError = (event: ErrorEvent) => {
    recordError(event.error ?? event.message, 'error');
  };
  const onRejection = (event: PromiseRejectionEvent) => {
    recordError(event.reason, 'rejection');
  };
  target.addEventListener('error', onError);
  target.addEventListener('unhandledrejection', onRejection);
  return () => {
    target.removeEventListener('error', onError);
    target.removeEventListener('unhandledrejection', onRejection);
  };
}
