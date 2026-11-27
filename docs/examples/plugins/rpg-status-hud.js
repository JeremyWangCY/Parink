/*@parink {
  "id": "rpg-status-hud",
  "name": "RPG 状态与检定面板（示例）",
  "version": "1.0.0",
  "description": "读取当前楼层变量与骰子引擎，在插件面板展示生命/理智进度条并支持一键检定。",
  "permissions": ["ui", "variables", "dice", "send"],
  "hooks": ["panel"]
} */

parink.on('panel', async ({ action, values }) => {
  let hp = Number((await parink.variables.get('hp')) ?? 100);
  let san = Number((await parink.variables.get('san')) ?? 80);
  let lastRoll = '';

  if (action === 'heal') {
    hp = Math.min(100, hp + 15);
    await parink.variables.set('hp', hp);
    parink.toast('生命值 +15');
  } else if (action === 'check') {
    const dc = Number(values.dc ?? 12);
    const res = await parink.dice.check('1d20', dc, 'normal');
    lastRoll = `1d20=${res.total} vs DC ${res.dc} → ${res.success ? '成功' : '失败'}（差值 ${res.margin}）`;
    parink.input(`[检定结果：${lastRoll}] `);
    parink.toast(lastRoll);
  }

  return [
    {
      type: 'card',
      title: '角色状态 HUD',
      subtitle: '实时同步楼层 MVU 变量',
      children: [
        { type: 'progress', label: '生命值 HP', value: hp, max: 100 },
        { type: 'progress', label: '理智值 SAN', value: san, max: 100 },
        {
          type: 'row',
          children: [
            { type: 'badge', text: hp > 30 ? '状态良好' : '濒危', tone: hp > 30 ? 'accent' : 'danger' },
            { type: 'button', id: 'heal', label: '恢复生命 (+15)' },
          ],
        },
      ],
    },
    { type: 'slider', id: 'dc', label: '检定难度 DC', value: Number(values.dc ?? 12), min: 5, max: 25, step: 1 },
    { type: 'button', id: 'check', label: '发起 d20 检定并填入输入框' },
    ...(lastRoll ? [{ type: 'text', text: lastRoll, style: 'caption' }] : []),
  ];
});
