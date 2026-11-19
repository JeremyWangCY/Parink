/**
 * 正文搜索结果预览截取（对齐 Kotlin `FloorSearch.snippet`）：
 * 换行压平；超长时把命中词留在靠前 1/3 处左右，掐头去尾加省略号。
 */
export function snippetAround(preview: string, query: string, size = 140): string {
  const flat = preview.replace(/\r?\n/g, ' ').trim();
  if (flat.length <= size) return flat;
  const q = query.trim();
  const at = q ? Math.max(0, flat.toLowerCase().indexOf(q.toLowerCase())) : 0;
  const maxStart = Math.max(0, flat.length - size);
  const start = Math.min(maxStart, Math.max(0, at - Math.floor(size / 3)));
  const end = Math.min(flat.length, start + size);
  const cut = flat.slice(start, end);
  return `${start > 0 ? '…' : ''}${cut}${end < flat.length ? '…' : ''}`;
}
