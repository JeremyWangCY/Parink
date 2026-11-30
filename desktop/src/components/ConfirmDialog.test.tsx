import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it } from 'vitest';
import { ConfirmDialog, ConfirmProvider, useConfirm } from './ConfirmDialog';
import { installMiniDom } from '../test/setupDom';


describe('ConfirmDialog 统一确认弹窗', () => {
  afterEach(() => {
    delete (globalThis as any).window;
    delete (globalThis as any).document;
  });

  it('渲染为 alertdialog，取消按钮排在首位且标记为默认安全动作', () => {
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
    expect(html).toContain('role="alertdialog"');
    expect(html).toContain('aria-modal="true"');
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

    // 4. 点击遮罩安全取消
    act(() => { opener.click(); });
    const backdrop = doc.querySelector('.confirm-backdrop');
    act(() => {
      backdrop.dispatchEvent({ type: 'mousedown', target: backdrop });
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
});
