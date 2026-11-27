import type { ReactNode } from 'react';

/**
 * Parink 手札风自绘线稿图标集
 *
 * 视觉规范（与米色手札 App 图标同族）：
 * - 24×24 画布，细笔画、圆角线帽 / 圆角连接，轮廓略带手绘般的轻微不规则；
 * - 单色描边，颜色一律走 currentColor，由 CSS 变量决定，SVG 内不写死颜色；
 * - 无渐变、无阴影、无填充面（除明确需要实心点 / 实心方块的图标外）。
 *
 * 图标 props 语义与原 lucide-react 调用点保持一致：
 *   size?: number        图标边长（px），默认 16
 *   className?: string   透传到 <svg>，供 .spin / 布局类名使用
 *   strokeWidth?: number 描边粗细，默认 1.6
 *   fill?: string        个别需要实心的图标（停止方块）覆盖 svg 填充
 */

export interface IconProps {
  size?: number;
  className?: string;
  strokeWidth?: number;
  fill?: string;
}

interface WrapperProps extends IconProps {
  label: string;
  children: ReactNode;
}

function Svg({ size = 16, className, strokeWidth = 1.6, fill, label, children }: WrapperProps) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill={fill ?? 'none'}
      stroke="currentColor"
      strokeWidth={strokeWidth}
      strokeLinecap="round"
      strokeLinejoin="round"
      className={className}
      role="img"
      aria-label={label}
    >
      {children}
    </svg>
  );
}

// ---- 对话 / 发消息 ----

// MessageSquare：对话气泡，侧边栏对话行与重命名输入前的对话图标
export function MessageSquare(props: IconProps) {
  return (
    <Svg {...props} label="对话">
      <path d="M4.2 5.6Q4 4.2 5.4 4.1h13.2Q20 4.2 19.8 5.6v8.6q.1 1.4-1.3 1.5H9.2l-4 3.8v-3.8h-.1q-1.3-.1-1.3-1.5z" />
    </Svg>
  );
}

// Send：纸飞机，输入框发送按钮
export function Send(props: IconProps) {
  return (
    <Svg {...props} label="发送">
      <path d="M4.2 12.1 20 4.4 13.6 19.7 11.1 13.5z" />
      <path d="M11.1 13.5 20 4.4" />
    </Svg>
  );
}

// ---- 设置 ----

// Settings2：标准齿轮轮廓，设置入口与模型管理按钮
export function Settings2(props: IconProps) {
  return (
    <Svg {...props} label="设置">
      <circle cx="12" cy="12" r="3" />
      <path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33h.08a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82v.08a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z" />
    </Svg>
  );
}

// Menu：三条横线，移动端左上角侧拉抽屉入口
export function Menu(props: IconProps) {
  return (
    <Svg {...props} label="菜单">
      <path d="M4 7h16M4 12h16M4 17h16" />
    </Svg>
  );
}

// SlidersHorizontal：横向滑杆，卡级设置标签页
export function SlidersHorizontal(props: IconProps) {
  return (
    <Svg {...props} label="滑杆设置">
      <path d="M4 6.5h16M4 12h16M4 17.5h16" />
      <circle cx="9" cy="6.5" r="1.7" />
      <circle cx="14" cy="12" r="1.7" />
      <circle cx="8" cy="17.5" r="1.7" />
    </Svg>
  );
}

// ---- 骰子 / 检定 ----

// Dices：骰子，骰盘入口与掷骰按钮
export function Dices(props: IconProps) {
  return (
    <Svg {...props} label="骰子">
      <rect x="4.2" y="4.2" width="15.6" height="15.6" rx="3.2" />
      <circle cx="9" cy="9" r="1.1" fill="currentColor" stroke="none" />
      <circle cx="15" cy="15" r="1.1" fill="currentColor" stroke="none" />
      <circle cx="15" cy="9" r="1.1" fill="currentColor" stroke="none" />
    </Svg>
  );
}

// Scale：天平，对抗检定标签页
export function Scale(props: IconProps) {
  return (
    <Svg {...props} label="对抗天平">
      <path d="M12 4v16M5 7.2h14M8 7.2 5.6 12.6M8 7.2l2.4 5.4M5.6 12.6q2.4 2 4.8 0M16 7.2l-2.4 5.4M16 7.2l2.4 5.4M13.6 12.6q2.4 2 4.8 0M9.5 20h5" />
    </Svg>
  );
}

// Sigma：求和符号，骰志统计汇总
export function Sigma(props: IconProps) {
  return (
    <Svg {...props} label="统计求和">
      <path d="M17 5H7.2L15 12 7.2 19H17" />
    </Svg>
  );
}

// History：时钟回环，骰志历史标签页
export function History(props: IconProps) {
  return (
    <Svg {...props} label="历史记录">
      <path d="M3.8 4.6H7.8V8.6" />
      <path d="M4.2 4.8A8.5 8.5 0 1 1 3.5 13" />
      <path d="M12 13V9.6M12 13l2.4 1.6" />
    </Svg>
  );
}

// ---- 插图 / 图库 ----

// Images：双图叠放，插图库入口与空图库占位
export function Images(props: IconProps) {
  return (
    <Svg {...props} label="图片图库">
      <rect x="8" y="7.6" width="12" height="9" rx="1.6" />
      <rect x="4" y="10.4" width="12" height="9" rx="1.6" />
      <circle cx="8.2" cy="13.2" r="0.9" fill="currentColor" stroke="none" />
      <path d="M5.4 17.6 9 14.4l2.6 2.4 1.8-1.6 2.4 2.2" />
    </Svg>
  );
}

// ImagePlus：图片加加号，楼层配图按钮
export function ImagePlus(props: IconProps) {
  return (
    <Svg {...props} label="添加插图">
      <rect x="4.4" y="5.6" width="15.2" height="11.8" rx="1.6" />
      <path d="M4.4 14.6 8.8 11.4l3.4 3 2.4-2.1 5 3" />
      <path d="M16.4 2.6v3M14.9 4.1h3" />
    </Svg>
  );
}

// ImageUp：图片带上行箭头，从本地图片更换封面
export function ImageUp(props: IconProps) {
  return (
    <Svg {...props} label="上传封面图">
      <rect x="4.4" y="5.6" width="15.2" height="11.8" rx="1.6" />
      <path d="M12 14.6V9.4M9.6 11.8 12 9.4l2.4 2.4" />
      <path d="M4.4 15.4 8.6 12l2.6 2.4" />
    </Svg>
  );
}

// GalleryVerticalEnd：竖排卡片列，图库分组空态
export function GalleryVerticalEnd(props: IconProps) {
  return (
    <Svg {...props} label="图库分组">
      <rect x="4.4" y="3.4" width="15.2" height="4.6" rx="1.2" />
      <rect x="4.4" y="9.7" width="15.2" height="4.6" rx="1.2" />
      <rect x="4.4" y="16" width="15.2" height="4.6" rx="1.2" />
    </Svg>
  );
}

// Palette：调色盘，插图风格设置标签页
export function Palette(props: IconProps) {
  return (
    <Svg {...props} label="配色风格">
      <path d="M12 3.6c-4.4 0-7.5 2.9-7.5 6.8 0 3.9 2.5 5.9 5 5.9 1.5 0 2 .9 2 1.9 0 1-.5 2.1 1 2.1 3.9 0 6.9-3.4 6.9-7.9 0-4.9-3-8.8-7.4-8.8z" />
      <circle cx="8.6" cy="9" r="0.9" fill="currentColor" stroke="none" />
      <circle cx="12" cy="7.6" r="0.9" fill="currentColor" stroke="none" />
      <circle cx="15.4" cy="9.6" r="0.9" fill="currentColor" stroke="none" />
      <circle cx="9.6" cy="13.6" r="0.9" />
    </Svg>
  );
}

// ---- 角色卡 ----

// BookOpen：翻开的书，世界书 / 卡片 / 工作台入口
export function BookOpen(props: IconProps) {
  return (
    <Svg {...props} label="角色卡与世界书">
      <path d="M12 6.6c-2-1.5-4.5-2-7-1.7V18c2.5-.3 5 .2 7 1.5 2-1.3 4.5-1.8 7-1.5V4.9c-2.5-.3-5.5.2-7 1.7z" />
      <path d="M12 6.6V19.5" />
    </Svg>
  );
}

// UserRound：圆形头像，玩家人设 / 角色档案标签页
export function UserRound(props: IconProps) {
  return (
    <Svg {...props} label="用户角色">
      <circle cx="12" cy="8" r="3.4" />
      <path d="M5.6 19.6c.9-3.9 3.4-5.5 6.4-5.5s5.5 1.6 6.4 5.5" />
    </Svg>
  );
}

// ---- 导出 / 导入 ----

// Download：箭头落盘，真实下载与导出按钮
export function Download(props: IconProps) {
  return (
    <Svg {...props} label="下载导出">
      <path d="M12 3.6v10.4M7.6 9.6 12 14l4.4-4.4" />
      <path d="M4 15.6v3.8q0 1.1 1.1 1.1h13.8q1.1 0 1.1-1.1v-3.8" />
    </Svg>
  );
}

// Import：箭头入托盘，导入角色卡 / 预设 / 模板
export function Import(props: IconProps) {
  return (
    <Svg {...props} label="导入">
      <path d="M12 3.6v10.4M7.6 9.6 12 14l4.4-4.4" />
      <path d="M4 17.6v1.8q0 1.1 1.1 1.1h13.8q1.1 0 1.1-1.1v-1.8" />
    </Svg>
  );
}

// FileJson：带花括号的文件，开场白统一生成结果
export function FileJson(props: IconProps) {
  return (
    <Svg {...props} label="JSON 文件">
      <path d="M6 3.6h8.8L18.4 7v13.4H6z" />
      <path d="M14.8 3.6V7h3.6" />
      <path d="M10 10.6c-1.2 0-1.2 1.4-1.2 2.4s0 2.4 1.2 2.4M14 10.6c1.2 0 1.2 1.4 1.2 2.4s0 2.4-1.2 2.4" />
    </Svg>
  );
}

// FileText：文档线条，提示词预览 / 小说导出 / 预设卷轴旁的文档
export function FileText(props: IconProps) {
  return (
    <Svg {...props} label="文档">
      <path d="M6 3.6h8.8L18.4 7v13.4H6z" />
      <path d="M14.8 3.6V7h3.6M9.2 12.4h5.6M9.2 15.8h3.8" />
    </Svg>
  );
}

// ---- 加号 / 删除 / 编辑 / 关闭 ----

// Plus：十字加号，新建对话 / 添加条目 / 新配置
export function Plus(props: IconProps) {
  return (
    <Svg {...props} label="新建添加">
      <path d="M12 5v14M5 12h14" />
    </Svg>
  );
}

// Trash2：废纸篓，删除卡片 / 对话 / 条目 / 插图
export function Trash2(props: IconProps) {
  return (
    <Svg {...props} label="删除">
      <path d="M4.6 6.6h14.8M9.6 6.6V4.9h4.8v1.7M6.6 6.6l.9 12.4h7.8l.9-12.4M10 10.6v4.8M14 10.6v4.8" />
    </Svg>
  );
}

// Pencil：铅笔，重命名对话 / 编辑楼层
export function Pencil(props: IconProps) {
  return (
    <Svg {...props} label="编辑">
      <path d="M17 3.2 20.8 7 8.3 19.5 4.2 19.8l.3-4.1z" />
      <path d="M14.2 6 18 9.8" />
    </Svg>
  );
}

// PenLine：带横线的笔，楼层审阅入口
export function PenLine(props: IconProps) {
  return (
    <Svg {...props} label="审阅批注">
      <path d="M17 4.2 20 7.2 10.4 16.8 7 16.8 7 13.4z" />
      <path d="M4 21h16" />
    </Svg>
  );
}

// X：叉号，关闭弹窗 / 抽屉 / 提示条
export function X(props: IconProps) {
  return (
    <Svg {...props} label="关闭">
      <path d="M6.2 6.2 17.8 17.8M17.8 6.2 6.2 17.8" />
    </Svg>
  );
}

export function Minus(props: IconProps) {
  return (
    <Svg {...props} label="最小化">
      <path d="M6 12h12" />
    </Svg>
  );
}

// ---- 箭头 / 折叠展开 ----

// ChevronDown：向下尖角，折叠展开与模型下拉
export function ChevronDown(props: IconProps) {
  return (
    <Svg {...props} label="展开向下">
      <path d="M6.2 9.6 12 15.4l5.8-5.8" />
    </Svg>
  );
}

// ChevronLeft：向左尖角，上一张插图 / 上一个 swipe
export function ChevronLeft(props: IconProps) {
  return (
    <Svg {...props} label="向左">
      <path d="M14.4 6.2 8.6 12l5.8 5.8" />
    </Svg>
  );
}

// ChevronRight：向右尖角，下一张插图 / 下一个 swipe
export function ChevronRight(props: IconProps) {
  return (
    <Svg {...props} label="向右">
      <path d="M9.6 6.2 15.4 12l-5.8 5.8" />
    </Svg>
  );
}

// ArrowUp：向上箭头，预设提示词条目上移
export function ArrowUp(props: IconProps) {
  return (
    <Svg {...props} label="上移">
      <path d="M12 19V5.2M8 9.2 12 5.2l4 4" />
    </Svg>
  );
}

// ArrowDown：向下箭头，预设提示词条目下移
export function ArrowDown(props: IconProps) {
  return (
    <Svg {...props} label="下移">
      <path d="M12 5.2V19M8 15l4 4 4-4" />
    </Svg>
  );
}

// MoreHorizontal：三点更多，楼层操作溢出菜单
export function MoreHorizontal(props: IconProps) {
  return (
    <Svg {...props} label="更多操作">
      <circle cx="5" cy="12" r="1.1" fill="currentColor" stroke="none" />
      <circle cx="12" cy="12" r="1.1" fill="currentColor" stroke="none" />
      <circle cx="19" cy="12" r="1.1" fill="currentColor" stroke="none" />
    </Svg>
  );
}

// MoreVertical：纵向三点，移动端顶栏更多菜单
export function MoreVertical(props: IconProps) {
  return (
    <Svg {...props} label="更多">
      <circle cx="12" cy="5" r="1.1" fill="currentColor" stroke="none" />
      <circle cx="12" cy="12" r="1.1" fill="currentColor" stroke="none" />
      <circle cx="12" cy="19" r="1.1" fill="currentColor" stroke="none" />
    </Svg>
  );
}

// ---- 刷新 / 重生成 ----

// RefreshCw：双向环形箭头，手动刷新列表 / 用量 / 提示词预览
export function RefreshCw(props: IconProps) {
  return (
    <Svg {...props} label="刷新">
      <path d="M20 12a8 8 0 0 0-13.5-5.8L4.5 8.5" />
      <path d="M4.5 4.5v4h4" />
      <path d="M4 12a8 8 0 0 0 13.5 5.8l2-2.3" />
      <path d="M19.5 19.5v-4h-4" />
    </Svg>
  );
}

// RotateCcw：逆时针回环箭头，重新生成 / 恢复原文
export function RotateCcw(props: IconProps) {
  return (
    <Svg {...props} label="重新生成">
      <path d="M4.6 9.2A8 8 0 1 1 4.1 13.6" />
      <path d="M4.6 4.4v4.8h4.8" />
    </Svg>
  );
}

// LoaderCircle：缺口圆环，加载中转圈（配合 .spin 旋转）
export function LoaderCircle(props: IconProps) {
  return (
    <Svg {...props} label="加载中">
      <path d="M12 3.5a8.5 8.5 0 1 1-8.5 8.5" />
    </Svg>
  );
}

// ---- 搜索 ----

// Search：放大镜，搜索楼层 / 角色标签 / 执行 SQL
export function Search(props: IconProps) {
  return (
    <Svg {...props} label="搜索">
      <circle cx="11" cy="11" r="6.4" />
      <path d="M15.6 15.6 20 20" />
    </Svg>
  );
}

// ---- 表格 / 记忆 / 提示词 ----

// Database：圆柱数据库，表格模板与表数据标签页
export function Database(props: IconProps) {
  return (
    <Svg {...props} label="数据表">
      <ellipse cx="12" cy="7" rx="6.5" ry="2.5" />
      <path d="M5.5 7v10c0 1.4 2.9 2.5 6.5 2.5s6.5-1.1 6.5-2.5V7" />
      <path d="M5.5 12c0 1.4 2.9 2.5 6.5 2.5s6.5-1.1 6.5-2.5" />
    </Svg>
  );
}

// Layers：叠层，长期记忆纪要标签页
export function Layers(props: IconProps) {
  return (
    <Svg {...props} label="记忆分层">
      <path d="M12 3.6 20 8l-8 4.5L4 8z" />
      <path d="m4 12.5 8 4.5 8-4.5M4 16.5l8 4.5 8-4.5" />
    </Svg>
  );
}

// Layers3：三层堆叠，工作台底部模型 / 保存信息
export function Layers3(props: IconProps) {
  return (
    <Svg {...props} label="分层信息">
      <path d="M12 3.4 20.2 8 12 12.6 3.8 8z" />
      <path d="m3.8 12 8.2 4.6 8.2-4.6" />
      <path d="m3.8 16 8.2 4.6 8.2-4.6" />
    </Svg>
  );
}

// ScrollText：卷轴，提示词预设标签页与空预设占位
export function ScrollText(props: IconProps) {
  return (
    <Svg {...props} label="提示词预设">
      <path d="M7.6 4.6h9.8q1.6 0 1.6 1.6v11.7q0 1.6-1.6 1.6H7.6" />
      <path d="M7.6 4.6q-2 0-2 2v10.9q0 2 2 2" />
      <path d="M9.6 8.6h5.8M9.6 12h5.8M9.6 15.4h3.4" />
    </Svg>
  );
}

// Braces：花括号，状态变量快照与扩展 JSON 标签页
export function Braces(props: IconProps) {
  return (
    <Svg {...props} label="代码结构">
      <path d="M9 4.6c-1.5 0-2 1-2 3v1.5c0 1.5-.5 2-2 2.4 1.5.4 2 .9 2 2.4V17c0 2 .5 3 2 3" />
      <path d="M15 4.6c1.5 0 2 1 2 3v1.5c0 1.5.5 2 2 2.4-1.5.4-2 .9-2 2.4V17c0 2-.5 3-2 3" />
    </Svg>
  );
}

// Code2：尖括号代码，正则 / 脚本标签页
export function Code2(props: IconProps) {
  return (
    <Svg {...props} label="代码脚本">
      <path d="m8 7-4.5 5L8 17M16 7l4.5 5L16 17M13.6 5.4 10.4 18.6" />
    </Svg>
  );
}

// ---- 插件 / 技能 ----

// Plug：电源插头，插件标签页
export function Plug(props: IconProps) {
  return (
    <Svg {...props} label="插件">
      <path d="M9 3.6V8M15 3.6V8" />
      <path d="M6.6 8h10.8v4.4q0 2-2 2H14v4.1h-4V14.4H8.6q-2 0-2-2z" />
    </Svg>
  );
}

// Wand2：魔法棒，写作技能标签页与定向改造按钮
export function Wand2(props: IconProps) {
  return (
    <Svg {...props} label="魔法改造">
      <path d="m5.4 18.6 9.2-9.2" />
      <path d="m15.6 3.4.5 2 2 .5-2 .5-.5 2-.5-2-2-.5 2-.5z" />
      <path d="m18.6 9.6.3.9.9.3-.9.3-.3.9-.3-.9-.9-.3.9-.3z" />
    </Svg>
  );
}

// Sparkles：四角星闪光，一键初始化 / 生成入库 / 运行步骤
export function Sparkles(props: IconProps) {
  return (
    <Svg {...props} label="闪光生成">
      <path d="m12 3.6 1.5 5.4 5.4 1.5-5.4 1.5L12 17.4l-1.5-5.4-5.4-1.5 5.4-1.5z" />
      <path d="m18.2 14.6.5 1.5 1.5.5-1.5.5-.5 1.5-.5-1.5-1.5-.5 1.5-.5z" />
    </Svg>
  );
}

// ---- 状态 / 其他 ----

// Check：细勾，保存确认 / 选中模型
export function Check(props: IconProps) {
  return (
    <Svg {...props} label="确认勾选">
      <path d="M5.2 12.6 10 17.4 18.8 7.6" />
    </Svg>
  );
}

// CheckCircle2：圆内勾，验收通过
export function CheckCircle2(props: IconProps) {
  return (
    <Svg {...props} label="验收通过">
      <circle cx="12" cy="12" r="8.4" />
      <path d="m8.1 12.6 2.7 2.7 5.1-5.6" />
    </Svg>
  );
}

// XCircle：圆内叉，验收失败
export function XCircle(props: IconProps) {
  return (
    <Svg {...props} label="验收失败">
      <circle cx="12" cy="12" r="8.4" />
      <path d="m9.1 9.1 5.8 5.8M14.9 9.1 9.1 14.9" />
    </Svg>
  );
}

// Activity：脉冲折线，运行状态 / 测试连接 / 用量页
export function Activity(props: IconProps) {
  return (
    <Svg {...props} label="运行活动">
      <path d="M3.6 12H8l2.5-5.6 3.5 11.2 2.5-5.6h3.9" />
    </Svg>
  );
}

// Save：软盘，保存各类配置 / 纪要 / 表数据
export function Save(props: IconProps) {
  return (
    <Svg {...props} label="保存">
      <path d="M5 3.6h10L19.4 8v12.4H5z" />
      <path d="M8 3.6V8.6h5.6V3.6M8.6 20.4v-5.6h6.8v5.6" />
    </Svg>
  );
}

// KeyRound：钥匙，模型服务与 API Key 入口
export function KeyRound(props: IconProps) {
  return (
    <Svg {...props} label="密钥">
      <circle cx="8.6" cy="12" r="3.5" />
      <path d="M12.1 12H20M16.6 12v3M18.6 12v2" />
    </Svg>
  );
}

// Info：圆圈 i，关于页与插图参数说明
export function Info(props: IconProps) {
  return (
    <Svg {...props} label="信息关于">
      <circle cx="12" cy="12" r="8.4" />
      <path d="M12 8.2h.01M12 11.2v5.3" />
    </Svg>
  );
}

// GitBranch：分叉枝杈，对话分支入口
export function GitBranch(props: IconProps) {
  return (
    <Svg {...props} label="分支">
      <circle cx="6.5" cy="6.5" r="2.2" />
      <circle cx="6.5" cy="17.5" r="2.2" />
      <circle cx="17.5" cy="7.5" r="2.2" />
      <path d="M6.5 8.7v6.6M17.5 9.7v3.8c0 2-2.5 3-6.5 3H8.7" />
    </Svg>
  );
}

// Clapperboard：场记板，剧情工具与剧本标签页
export function Clapperboard(props: IconProps) {
  return (
    <Svg {...props} label="剧本剧情">
      <path d="M4 8.6h16V19.6H4z" />
      <path d="m3.6 5.6 16.8 2-.4 2-16.8-2z" />
      <path d="m7.6 5.9 1.6 2.3M12 6.4l1.6 2.3M16.4 6.9l1.6 2.3" />
    </Svg>
  );
}

// Lightbulb：灯泡，伏笔与线索标签页
export function Lightbulb(props: IconProps) {
  return (
    <Svg {...props} label="伏笔线索">
      <path d="M12 3.6c-3.2 0-5.5 2.5-5.5 5.4 0 2.2 1.3 3.8 2.7 4.9v2.5h5.6v-2.5c1.4-1.1 2.7-2.7 2.7-4.9 0-2.9-2.3-5.4-5.5-5.4z" />
      <path d="M9.6 18.6h4.8M10.1 20.5h3.8" />
    </Svg>
  );
}

// ListChecks：带勾清单，剧情线程与可选行动标签页
export function ListChecks(props: IconProps) {
  return (
    <Svg {...props} label="清单条目">
      <path d="m3.6 6.6 1.9 1.9 3-3M11 7h9M3.6 12l1.9 1.9 3-3M11 12.5h9M3.6 17.6l1.9 1.9 3-3M11 18h9" />
    </Svg>
  );
}

// Type：字母 T，阅读排版字号设置
export function Type(props: IconProps) {
  return (
    <Svg {...props} label="字号排版">
      <path d="M5.6 5h12.8M12 5v14M9 19h6" />
    </Svg>
  );
}

// Volume2：扬声器加声波，楼层朗读
export function Volume2(props: IconProps) {
  return (
    <Svg {...props} label="朗读音量">
      <path d="M4 9.6v4.8h3.5L12.4 18.6V5.4L7.5 9.6z" />
      <path d="M15.4 9.6a3.5 3.5 0 0 1 0 4.8M17.6 7.6a6.4 6.4 0 0 1 0 8.8" />
    </Svg>
  );
}

// Maximize2：对角外扩四角，进入阅读沉浸模式
export function Maximize2(props: IconProps) {
  return (
    <Svg {...props} label="放大沉浸">
      <path d="M4.6 9V4.6H9M15 4.6h4.4V9M19.4 15v4.4H15M9 19.4H4.6V15" />
    </Svg>
  );
}

// Minimize2：对角内收四角，退出阅读沉浸模式
export function Minimize2(props: IconProps) {
  return (
    <Svg {...props} label="收缩退出">
      <path d="M9 4.6V9H4.6M9 9 4.6 4.6M15 4.6V9h4.4M15 9l4.4-4.4M9 19.4V15H4.6M9 15l-4.4 4.4M15 19.4V15h4.4M15 15l4.4 4.4" />
    </Svg>
  );
}

// Square：实心方块，停止生成按钮（fill 由调用点传入 currentColor）
export function Square(props: IconProps) {
  return (
    <Svg {...props} label="停止" fill={props.fill ?? 'currentColor'}>
      <rect x="6.2" y="6.2" width="11.6" height="11.6" rx="2" />
    </Svg>
  );
}

// Globe：地球，联网搜索插件启用后输入框旁的联网入口
export function Globe(props: IconProps) {
  return (
    <Svg {...props} label="联网">
      <circle cx="12" cy="12" r="9" />
      <path d="M3 12h18" />
      <path d="M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18" />
    </Svg>
  );
}

// AlertTriangle：警示三角，危险确认弹窗标题提示
export function AlertTriangle(props: IconProps) {
  return (
    <Svg {...props} label="警告">
      <path d="M12 4.2 20.2 18.8H3.8z" />
      <path d="M12 9.8v4.2M12 16.6h.01" />
    </Svg>
  );
}

export function Copy(props: IconProps) {
  return (
    <Svg {...props} label="复制">
      <rect x="9" y="9" width="11" height="11" rx="2" />
      <path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1" />
    </Svg>
  );
}

export function Upload(props: IconProps) {
  return (
    <Svg {...props} label="上传导入">
      <path d="M12 16V4M7.5 8.5 12 4l4.5 4.5M4 16v2.5A1.5 1.5 0 0 0 5.5 20h13a1.5 1.5 0 0 0 1.5-1.5V16" />
    </Svg>
  );
}

// Terminal：终端/日志图标，设置中心最底部日志入口
export function Terminal(props: IconProps) {
  return (
    <Svg {...props} label="日志">
      <rect x="3.5" y="4.5" width="17" height="15" rx="2.6" />
      <path d="m7.5 9.5 3 2.5-3 2.5M12.5 14.5h4" />
    </Svg>
  );
}
