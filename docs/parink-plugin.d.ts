// Parink Plugin SDK v2 — TypeScript Type Definitions
// 在插件文件顶部加上 `/// <reference path="./parink-plugin.d.ts" />` 即可获得完整自动补全。

export type PanelNode =
  | { type: 'text'; text: string; style?: 'title' | 'body' | 'caption' }
  | { type: 'button'; id: string; label: string }
  | { type: 'input'; id: string; label?: string; value?: string; lines?: number }
  | { type: 'toggle'; id: string; label?: string; value?: boolean }
  | { type: 'select'; id: string; label?: string; options: string[]; value?: string }
  | { type: 'badge'; text: string; tone?: 'default' | 'accent' | 'warn' | 'danger' }
  | { type: 'progress'; label?: string; value: number; max?: number }
  | { type: 'slider'; id: string; label?: string; value: number; min: number; max: number; step?: number }
  | { type: 'number'; id: string; label?: string; value: number; min?: number; max?: number; step?: number }
  | { type: 'image'; src: string; alt?: string; caption?: string }
  | { type: 'card'; title?: string; subtitle?: string; children: PanelNode[] }
  | { type: 'list'; items: Array<{ title: string; subtitle?: string; badge?: string; actionId?: string }> }
  | { type: 'row'; children: PanelNode[] }
  | { type: 'column'; children: PanelNode[] }
  | { type: 'divider' };

export interface ParinkFetchResponse {
  status: number;
  ok: boolean;
  headers: Record<string, string>;
  text(): Promise<string>;
  json<T = unknown>(): Promise<T>;
}

export interface ParinkSDK {
  readonly sdkVersion: 2;
  storage: Record<string, unknown>;
  readonly config: Record<string, unknown>;

  on(event: 'prompt', fn: (ctx: { chatId: string; messages: Array<{ role: string; content: string }> }) => unknown): void;
  on(event: 'beforeSend', fn: (ctx: { chatId: string; text: string }) => string | { text?: string; cancel?: boolean; reply?: string } | void | Promise<unknown>): void;
  on(event: 'afterGenerate', fn: (ctx: { chatId: string; text: string }) => string | { text: string } | void | Promise<unknown>): void;
  on(event: 'reply', fn: (ctx: { chatId: string; message: { id: number; role: string; content: string } }) => unknown): void;
  on(event: 'onChatOpen', fn: (ctx: { chatId: string }) => unknown): void;
  on(event: 'onFloorRollback', fn: (ctx: { chatId: string; keepThroughSeq: number }) => unknown): void;
  on(event: 'panel', fn: (ctx: { action: string | null; values: Record<string, unknown>; chatId?: string; messages?: unknown[]; variables?: Record<string, unknown> }) => PanelNode[] | Promise<PanelNode[]>): void;
  on(event: string, fn: (...args: any[]) => unknown): void;

  tool(name: string, fn: (args: Record<string, unknown>, ctx: { chatId: string; messages: unknown[] }) => unknown): void;
  command(name: string, fn: (args: string, ctx: { command: string; args: string; chatId: string | null }) => string | void | Promise<string | void>): void;

  fetch(url: string, init?: { method?: string; headers?: Record<string, string>; body?: unknown }): Promise<ParinkFetchResponse>;
  ask(
    prompt: string | Array<{ role: 'user' | 'assistant'; content: string }>,
    options?: { system?: string; profileId?: string; temperature?: number; maxTokens?: number },
  ): Promise<string>;

  models: {
    list(): Promise<Array<{ id: string; name: string; kind: string; model: string; contextSize: number }>>;
  };

  chatStorage: {
    get<T = unknown>(key?: string | null, chatId?: string): Promise<T>;
    set(key: string, value: unknown, chatId?: string): Promise<Record<string, unknown>>;
    replace(data: Record<string, unknown>, chatId?: string): Promise<Record<string, unknown>>;
  };

  chat: {
    info(chatId?: string): Promise<{ chatId: string; cardId: string; title: string; messageCount: number; updatedAt: number }>;
    messages(options?: { chatId?: string; limit?: number; offset?: number; role?: 'user' | 'assistant' }): Promise<{ total: number; messages: Array<{ id: number; seq: number; role: string; content: string; createdAt: number; variables: Record<string, unknown> | null }> }>;
    search(query: string, options?: { chatId?: string; limit?: number }): Promise<Array<{ id: number; seq: number; role: string; content: string }>>;
    editMessage(messageId: number, content: string): Promise<{ id: number; seq: number; content: string }>;
    appendMessage(role: 'user' | 'assistant', content: string, chatId?: string): Promise<{ id: number; seq: number; role: string; content: string }>;
  };

  card: {
    get(options?: { chatId?: string; cardId?: string }): Promise<{
      id: string; name: string; description: string; personality: string;
      scenario: string; firstMes: string; mesExample: string; tags: string[];
      settings: Record<string, unknown>;
    }>;
  };

  persona: {
    get(): Promise<{ name: string; description: string }>;
  };

  worldbook: {
    list(options?: { chatId?: string; cardId?: string }): Promise<Array<{ uid: number; comment: string; keys: string[]; enabled: boolean; constant: boolean; order: number; chars: number }>>;
    search(query: string, options?: { chatId?: string; cardId?: string; limit?: number }): Promise<Array<{ uid: number; comment: string; keys: string[]; enabled: boolean; constant: boolean; content: string }>>;
    get(uid: number, options?: { chatId?: string; cardId?: string }): Promise<Record<string, unknown>>;
    upsert(entry: Record<string, unknown>, options?: { chatId?: string; cardId?: string; book?: string }): Promise<{ book: string; uid: number }>;
  };

  sheets: {
    list(options?: { chatId?: string; cardId?: string }): Promise<Array<{ name: string; columns: string[]; frequency: number; export: unknown }>>;
    read(table?: string, chatId?: string): Promise<Record<string, Array<Record<string, string>>> | Array<Record<string, string>>>;
    write(table: string, rows: Array<Record<string, string>>, chatId?: string): Promise<{ ok: boolean; table: string }>;
  };

  variables: {
    get<T = unknown>(path?: string, chatId?: string): Promise<T>;
    set(path: string, value: unknown, chatId?: string): Promise<Record<string, unknown>>;
  };

  story: {
    get(chatId?: string): Promise<{ threads: unknown[]; clues: unknown[]; options: string[]; plotThreads: unknown[] }>;
    save(state: { threads?: unknown[]; clues?: unknown[]; options?: string[] }, chatId?: string): Promise<unknown>;
  };

  dice: {
    roll(expression: string): Promise<{ expression: string; total: number; rolls: number[]; kept: number[]; modifier: number }>;
    check(expression: string, dc: number, mode?: 'normal' | 'advantage' | 'disadvantage'): Promise<{ expression: string; total: number; dc: number; success: boolean; margin: number; mode: string }>;
  };

  toast(message: unknown): void;
  input(text: unknown): void;
  send(text: unknown): void;
  log(...args: unknown[]): void;
}

declare global {
  const parink: ParinkSDK;
  /** 旧插件文件里的别名，等价于 `parink`；新插件只用 `parink`。 */
  const gorp: ParinkSDK;
}
