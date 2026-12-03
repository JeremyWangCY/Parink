import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ConfirmDialog, ConfirmProvider, useConfirm } from './ConfirmDialog';
import { __resetBackStackForTest, pushEscapeHandler } from '../lib/backStack';
import { installMiniDom } from '../test/setupDom';


describe('ConfirmDialog 统一确认弹窗', () => {
  afterEach(() => {
    __resetBackStackForTest();
    delete (globalThis as any).HTMLDialogElement;
    delete (globalThis as any).window;
    delete (globalThis as any).document;
  });

  it('渲染为原生 <dialog role="alertdialog">，不重复写 aria-modal，取消按钮排在首位且标记为默认安全动作', () => {
    const html = renderToStaticMarkup(
      <ConfirmDialog
        open={true}
        title="删除角色卡"
        message="删除「艾拉」及其全部对话？此操作不可撤销。"
        confirmLabel="确认删除"
        onConfirm={() => undefined}
        onCancel={() => undefined}
      />,
    );
    expect(html).toContain('<dialog');
    expect(html).toContain('role="alertdialog"');
    expect(html).toContain('closedby="any"');
    expect(html).not.toContain('aria-modal="true"');
    expect(html).toContain('data-default-action="cancel"');
    const cancelIdx = html.indexOf('取消');
    const confirmIdx = html.indexOf('确认删除');
    expect(cancelIdx).toBeGreaterThan(-1);
    expect(confirmIdx).toBeGreaterThan(cancelIdx);
  });

  it('打开时默认聚焦取消按钮，Escape / 点遮罩 / 取消返回 false，确认返回 true', async () => {
    const { doc, win, body } = installMiniDom();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    const results: boolean[] = [];
    let triggerConfirm!: () => void;

    function Trigger() {
      const confirm = useConfirm();
      triggerConfirm = () => {
        void confirm({
          title: '删除世界书',
          message: '确认删除？',
          confirmLabel: '确认删除',
          tone: 'danger',
        }).then((accepted) => results.push(accepted));
      };
      return <button type="button" className="opener" onClick={triggerConfirm}>删除</button>;
    }

    act(() => {
      root.render(
        <ConfirmProvider>
          <Trigger />
        </ConfirmProvider>,
      );
    });
    const opener = container.querySelector('.opener');
    opener.focus();

    // 1. 打开后默认聚焦取消按钮
    act(() => { opener.click(); });
    const cancelBtn = doc.querySelector('.confirm-cancel');
    const confirmBtn = doc.querySelector('.confirm-danger');
    expect(cancelBtn).not.toBeNull();
    expect(confirmBtn).not.toBeNull();
    expect(doc.activeElement === cancelBtn).toBe(true);

    // Tab 切换到确认按钮，再 Tab 绕回取消按钮
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Tab', shiftKey: false }); });
    expect(doc.activeElement === confirmBtn).toBe(true);
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Tab', shiftKey: false }); });
    expect(doc.activeElement === cancelBtn).toBe(true);

    // 2. Escape 安全取消，焦点回到触发按钮
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    await act(async () => { await Promise.resolve(); });
    expect(results).toEqual([false]);
    expect(doc.querySelector('[role="alertdialog"]')).toBeNull();
    expect(doc.activeElement === opener).toBe(true);

    // 3. 点击取消按钮返回 false
    act(() => { opener.click(); });
    act(() => { doc.querySelector('.confirm-cancel').click(); });
    await act(async () => { await Promise.resolve(); });
    expect(results).toEqual([false, false]);

    // 4. 点击弹窗内部区域（如 padding）不关闭；点击弹窗外部（遮罩）安全取消
    act(() => { opener.click(); });
    const dialog = doc.querySelector('dialog.confirm-dialog');
    expect(dialog).not.toBeNull();
    act(() => {
      dialog.dispatchEvent({ type: 'pointerdown', target: dialog, clientX: 150, clientY: 120 });
      dialog.dispatchEvent({ type: 'pointerup', target: dialog, clientX: 150, clientY: 120 });
    });
    await act(async () => { await Promise.resolve(); });
    expect(results).toEqual([false, false]);
    expect(doc.querySelector('dialog.confirm-dialog')).not.toBeNull();

    act(() => {
      dialog.dispatchEvent({ type: 'pointerdown', target: dialog, clientX: 10, clientY: 10 });
      dialog.dispatchEvent({ type: 'pointerup', target: dialog, clientX: 10, clientY: 10 });
    });
    await act(async () => { await Promise.resolve(); });
    expect(results).toEqual([false, false, false]);

    // 5. 点击确认返回 true
    act(() => { opener.click(); });
    act(() => { doc.querySelector('.confirm-danger').click(); });
    await act(async () => { await Promise.resolve(); });
    expect(results).toEqual([false, false, false, true]);

    act(() => { root.unmount(); });
  });

  it('原生 showModal() 环境下通过 cancel 事件关闭，且 Esc 不会误关底层面板', async () => {
    const { doc, win, body } = installMiniDom();
    const origCreateElement = doc.createElement.bind(doc);
    let activeModal: any = null;
    const showModalSpy = vi.fn(function (this: any) {
      this.open = true;
      this.setAttribute('open', '');
      activeModal = this;
    });
    const closeSpy = vi.fn(function (this: any) {
      this.open = false;
      this.removeAttribute('open');
      if (activeModal === this) activeModal = null;
    });
    class FakeDialogElement {
      showModal = showModalSpy;
      close = closeSpy;
    }
    (globalThis as any).HTMLDialogElement = FakeDialogElement;
    doc.createElement = (tag: string) => {
      const node = origCreateElement(tag);
      if (tag.toLowerCase() === 'dialog') {
        node.open = false;
        node.returnValue = '';
        node.showModal = showModalSpy;
        node.close = closeSpy;
      }
      return node;
    };
    const origQuerySelector = doc.querySelector.bind(doc);
    doc.querySelector = (sel: string) => (sel === 'dialog:modal' ? activeModal : origQuerySelector(sel));

    const underlyingEsc = vi.fn();
    const offUnderlying = pushEscapeHandler(underlyingEsc);
    const onCancel = vi.fn();

    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);
    act(() => {
      root.render(
        <ConfirmDialog
          open={true}
          title="确认"
          message="原生模态测试"
          onConfirm={() => undefined}
          onCancel={onCancel}
        />,
      );
    });

    expect(showModalSpy).toHaveBeenCalledTimes(1);
    const dialog = doc.querySelector('dialog.confirm-dialog');
    expect(dialog).not.toBeNull();

    // 当原生 dialog:modal 打开时，window Esc 不触发底层面板
    act(() => { win.dispatchEvent({ type: 'keydown', key: 'Escape' }); });
    expect(underlyingEsc).not.toHaveBeenCalled();

    // 浏览器原生 CloseWatcher 触发 cancel 事件 -> 安全取消并调用 close()
    act(() => { dialog.dispatchEvent({ type: 'cancel', cancelable: true }); });
    expect(onCancel).toHaveBeenCalledTimes(1);
    expect(closeSpy).toHaveBeenCalled();

    offUnderlying();
    act(() => { root.unmount(); });
  });

  it('useModalDialog 在异步派发 close 事件时不会因程序关闭误触发 onCancel，而外部 close 仍会触发', async () => {
    const { doc, body } = installMiniDom();
    const origCreateElement = doc.createElement.bind(doc);
    let dialogNode: any = null;
    const queuedCloseTasks: Array<() => void> = [];
    const showModalSpy = vi.fn(function (this: any) {
      this.open = true;
      this.setAttribute('open', '');
    });
    const closeSpy = vi.fn(function (this: any) {
      this.open = false;
      this.removeAttribute('open');
      // 模拟 HTML 规范中 close 事件作为异步任务派发
      queuedCloseTasks.push(() => this.dispatchEvent({ type: 'close' }));
    });
    class FakeDialogElement {
      showModal = showModalSpy;
      close = closeSpy;
    }
    (globalThis as any).HTMLDialogElement = FakeDialogElement;
    doc.createElement = (tag: string) => {
      const node = origCreateElement(tag);
      if (tag.toLowerCase() === 'dialog') {
        node.open = false;
        node.returnValue = '';
        node.showModal = showModalSpy;
        node.close = closeSpy;
        dialogNode = node;
      }
      return node;
    };

    const onConfirm = vi.fn();
    const onCancel = vi.fn();
    const container = doc.createElement('div');
    body.appendChild(container);
    const root = createRoot(container);

    // 模拟调用方在点击确认后保持 open={true}（例如连续确认场景）
    act(() => {
      root.render(
        <ConfirmDialog
          open={true}
          title="连续确认"
          message="第一步"
          onConfirm={onConfirm}
          onCancel={onCancel}
        />,
      );
    });
    expect(dialogNode).not.toBeNull();

    // 点击确认 -> closeDialog() 同步调用 dialog.close()，close 事件排队到下一任务
    act(() => { doc.querySelector('.confirm-danger').click(); });
    expect(onConfirm).toHaveBeenCalledTimes(1);
    expect(queuedCloseTasks.length).toBe(1);

    // 异步 close 事件到达时必须被 closingProgrammaticallyRef 吞掉，不能误触 onCancel
    act(() => { queuedCloseTasks.shift()?.(); });
    expect(onCancel).not.toHaveBeenCalled();

    // 之后若浏览器非程序性地触发外部 close（如轻关闭/强关），仍应正常通知 onCancel
    act(() => { dialogNode.dispatchEvent({ type: 'close' }); });
    expect(onCancel).toHaveBeenCalledTimes(1);

    act(() => { root.unmount(); });
  });
});
