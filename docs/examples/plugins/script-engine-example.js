/*@parink {
  "id": "script-engine-example",
  "name": "外置剧本推进器（示例）",
  "version": "1.0.0",
  "description": "演示第三方插件如何用 chatStorage + prompt + reply + panel + /script 命令实现独立的章节剧本推进。",
  "permissions": ["prompt", "storage", "ui", "commands"],
  "hooks": ["prompt", "reply", "panel", "command"],
  "commands": [
    { "name": "script", "description": "查看或跳转剧本章节（/script next | /script prev | /script reset）", "usage": "/script [next|prev|reset]" }
  ]
} */

const DEFAULT_SCENES = [
  '第一幕：雨夜车站，主角在检票口遇到撑着黑伞的神秘来客。',
  '第二幕：列车驶入隧道，灯光闪烁后桌上多出一封没有署名的信。',
  '第三幕：终点站雾气弥漫，真相与抉择摆在眼前。',
];

async function loadState() {
  const saved = (await parink.chatStorage.get()) || {};
  return {
    scenes: Array.isArray(saved.scenes) && saved.scenes.length ? saved.scenes : DEFAULT_SCENES,
    index: typeof saved.index === 'number' ? saved.index : 0,
    autoAdvance: saved.autoAdvance !== false,
  };
}

parink.on('prompt', async () => {
  const st = await loadState();
  const scene = st.scenes[st.index];
  if (!scene) return '';
  return `当前章节（${st.index + 1}/${st.scenes.length}）：${scene}\n请自然推进本幕情节，尊重玩家自由选择。`;
});

parink.on('reply', async () => {
  const st = await loadState();
  if (st.autoAdvance && st.index < st.scenes.length - 1) {
    await parink.chatStorage.set('index', st.index + 1);
  }
});

parink.command('script', async (args) => {
  const st = await loadState();
  const cmd = args.trim().toLowerCase();
  if (cmd === 'next') {
    const next = Math.min(st.scenes.length - 1, st.index + 1);
    await parink.chatStorage.set('index', next);
    return `已推进至第 ${next + 1}/${st.scenes.length} 幕`;
  }
  if (cmd === 'prev') {
    const prev = Math.max(0, st.index - 1);
    await parink.chatStorage.set('index', prev);
    return `已退回至第 ${prev + 1}/${st.scenes.length} 幕`;
  }
  if (cmd === 'reset') {
    await parink.chatStorage.set('index', 0);
    return '剧本进度已重置为第 1 幕';
  }
  return `当前第 ${st.index + 1}/${st.scenes.length} 幕：${st.scenes[st.index] || '已完成'}`;
});

parink.on('panel', async ({ action, values }) => {
  const st = await loadState();
  if (action === 'save') {
    const raw = String(values.scenesText || '').split('\n').map(s => s.trim()).filter(Boolean);
    await parink.chatStorage.replace({
      scenes: raw.length ? raw : DEFAULT_SCENES,
      index: Math.min(st.index, Math.max(0, raw.length - 1)),
      autoAdvance: Boolean(values.autoAdvance),
    });
    parink.toast('剧本已保存');
  } else if (action === 'prev') {
    await parink.chatStorage.set('index', Math.max(0, st.index - 1));
  } else if (action === 'next') {
    await parink.chatStorage.set('index', Math.min(st.scenes.length - 1, st.index + 1));
  }
  const cur = await loadState();
  return [
    {
      type: 'card',
      title: '当前剧本进度',
      subtitle: cur.scenes[cur.index] || '无内容',
      children: [
        { type: 'progress', label: '章节进度', value: cur.index + 1, max: cur.scenes.length },
        {
          type: 'row',
          children: [
            { type: 'button', id: 'prev', label: '上一幕' },
            { type: 'button', id: 'next', label: '下一幕' },
          ],
        },
      ],
    },
    { type: 'toggle', id: 'autoAdvance', label: '每轮自动推进一幕', value: cur.autoAdvance },
    { type: 'input', id: 'scenesText', label: '剧本大纲（每行一幕）', value: cur.scenes.join('\n'), lines: 5 },
    { type: 'button', id: 'save', label: '保存剧本' },
  ];
});
