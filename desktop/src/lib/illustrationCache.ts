import { api } from './api';

const MAX_ENTRIES = 60;
const cache = new Map<string, string>();
const inflight = new Map<string, Promise<string>>();

function makeKey(chatId: string, id: string): string {
  return `${chatId}:${id}`;
}

function touch(key: string, value: string) {
  cache.delete(key);
  cache.set(key, value);
  if (cache.size > MAX_ENTRIES) {
    const oldest = cache.keys().next().value;
    if (oldest !== undefined) cache.delete(oldest);
  }
}

/** 有界 LRU + 并发去重的插图 Data URL 读取器，避免抽屉与正文重复拉取 Base64。 */
export function loadIllustrationData(chatId: string, id: string): Promise<string> {
  const key = makeKey(chatId, id);
  const hit = cache.get(key);
  if (hit !== undefined) {
    touch(key, hit);
    return Promise.resolve(hit);
  }
  const pending = inflight.get(key);
  if (pending) return pending;
  const req = api
    .illustrationData(chatId, id)
    .then((data) => {
      if (data) touch(key, data);
      inflight.delete(key);
      return data;
    })
    .catch((err) => {
      inflight.delete(key);
      throw err;
    });
  inflight.set(key, req);
  return req;
}

export function clearIllustrationCache(chatId?: string) {
  if (!chatId) {
    cache.clear();
    return;
  }
  const prefix = `${chatId}:`;
  for (const key of Array.from(cache.keys())) {
    if (key.startsWith(prefix)) cache.delete(key);
  }
}
