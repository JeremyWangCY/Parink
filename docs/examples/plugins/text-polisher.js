/*@parink {
  "id": "text-polisher",
  "name": "输入输出拦截与速记命令（示例）",
  "version": "1.0.0",
  "description": "演示 beforeSend 改写输入、afterGenerate 清洗多余空行，以及 /note 斜杠命令写入按对话笔记。",
  "permissions": ["storage", "commands"],
  "hooks": ["beforeSend", "afterGenerate", "command"],
  "commands": [
    { "name": "note", "description": "记录或查看本对话速记（/note 内容 | /note）", "usage": "/note [内容]" }
  ]
} */

parink.on('beforeSend', ({ text }) => {
  // 示例：把以 `//` 开头的快捷旁白自动包装成 OOC 指令
  if (text.trim().startsWith('//')) {
    return { text: `（旁白指令：${text.trim().slice(2).trim()}）` };
  }
});

parink.on('afterGenerate', ({ text }) => {
  // 清洗连续 3 个以上空行
  return { text: String(text || '').replace(/\n{3,}/g, '\n\n').trim() };
});

parink.command('note', async (args) => {
  const notes = (await parink.chatStorage.get('notes')) || [];
  if (!args.trim()) {
    return notes.length ? `本对话共 ${notes.length} 条速记：${notes.join('；')}` : '暂无速记，输入 /note 内容 添加';
  }
  const next = [...notes, args.trim()];
  await parink.chatStorage.set('notes', next);
  return `已记下第 ${next.length} 条速记`;
});
