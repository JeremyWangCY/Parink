import { describe, expect, it } from 'vitest';
import { uia, UIA_IDS } from './uia';
import topBarSource from '../components/TopBar.tsx?raw';
import sidebarSource from '../components/Sidebar.tsx?raw';
import chatViewSource from '../components/ChatView.tsx?raw';
import inspectorSource from '../components/Inspector.tsx?raw';
import settingsCenterSource from '../components/SettingsCenter.tsx?raw';
import workbenchSource from '../components/Workbench.tsx?raw';

describe('UIA automation identifiers (#23)', () => {
  it('emits stable id, data-testid, and optional aria-label', () => {
    expect(uia('parink-topbar', '顶栏')).toEqual({
      id: 'parink-topbar',
      'data-testid': 'parink-topbar',
      'aria-label': '顶栏',
    });
    expect(uia('parink-topbar-brand')).toEqual({
      id: 'parink-topbar-brand',
      'data-testid': 'parink-topbar-brand',
    });
  });

  it('keeps all static AutomationId values unique and prefixed with parink-', () => {
    const ids: string[] = [];
    for (const group of Object.values(UIA_IDS)) {
      for (const [key, value] of Object.entries(group)) {
        if (key.endsWith('Prefix')) {
          expect(value.startsWith('parink-')).toBe(true);
          continue;
        }
        expect(value.startsWith('parink-')).toBe(true);
        ids.push(value);
      }
    }
    expect(new Set(ids).size).toBe(ids.length);
  });

  it('covers all six core desktop surfaces with UIA hooks', () => {
    const surfaceContracts: Array<[string, string, string[]]> = [
      ['TopBar.tsx', topBarSource, ['UIA_IDS.topbar.root', 'UIA_IDS.topbar.readingTrigger', 'UIA_IDS.topbar.moreTrigger', 'UIA_IDS.topbar.settings', 'UIA_IDS.topbar.winClose']],
      ['Sidebar.tsx', sidebarSource, ['UIA_IDS.sidebar.root', 'UIA_IDS.sidebar.newChat', 'UIA_IDS.sidebar.importCard', 'UIA_IDS.sidebar.cards']],
      ['ChatView.tsx', chatViewSource, ['UIA_IDS.chat.root', 'UIA_IDS.chat.empty', 'UIA_IDS.chat.messages', 'UIA_IDS.chat.composer', 'UIA_IDS.chat.send']],
      ['Inspector.tsx', inspectorSource, ['UIA_IDS.inspector.root', 'UIA_IDS.inspector.tabs', 'UIA_IDS.inspector.tabPrefix', 'UIA_IDS.inspector.settleMvu']],
      ['SettingsCenter.tsx', settingsCenterSource, ['UIA_IDS.settings.root', 'UIA_IDS.settings.nav', 'UIA_IDS.settings.tabPrefix', 'UIA_IDS.settings.close']],
      ['Workbench.tsx', workbenchSource, ['UIA_IDS.workbench.root', 'UIA_IDS.workbench.init', 'UIA_IDS.workbench.steps', 'UIA_IDS.workbench.save']],
    ];
    for (const [file, source, tokens] of surfaceContracts) {
      for (const token of tokens) {
        expect(source, `${file} missing ${token}`).toContain(token);
      }
    }
  });
});
