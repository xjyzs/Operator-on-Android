# Operator - 能后台操作手机的 AI Agent

![构建状态](https://img.shields.io/github/actions/workflow/status/xjyzs/operator-on-android/.github/workflows/android.yml?style=flat-square)

**简体中文** | [English](README_EN.md)

## 让 AI 以写代码的方式操作手机，充分释放 AI 的执行能力

## 它能干什么

| 界面操作时用 JS 代码辅助决策                                                                                        | 提示词: 在GitHub找今天的热点，用mt管理器放到md文件里                                                                  |
|---------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------|
| <img height="480" alt="JS" src="https://github.com/user-attachments/assets/a79bd854-5f92-406a-9264-ccbd6fe0e8f5" /> | <img height="360" alt="界面" src="https://github.com/user-attachments/assets/8c1824ae-afcf-4456-86db-b9e1e6b0c643" /> |

## 界面展示

| 虚拟屏实时预览与接管                                                                                                                  | 对话界面与灵动岛提醒                                                                                                                  | 模型配置与预见性返回手势                                                                                                                  |
|---------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------|
| <img height="360" alt="虚拟屏实时预览与接管" src="https://github.com/user-attachments/assets/8afcf64b-8b3c-4a52-bca3-9b9476fda191" /> | <img height="360" alt="对话界面与灵动岛提醒" src="https://github.com/user-attachments/assets/ceb11b54-28f3-4c46-8b94-5df23936db3d" /> | <img height="360" alt="模型配置与预见性返回手势" src="https://github.com/user-attachments/assets/f6b9019a-444f-43c6-9ec1-2f0b592c3e3b" /> |

## 传统纯视觉 Agent VS Operator

| 传统纯视觉 Agent         | Operator                                                                   |
|--------------------------|----------------------------------------------------------------------------|
| 一轮看一张截图, 执行一步 | 可编写复杂 JS 脚本, 在一轮内判断屏幕布局、完成操作并选择性返回截图与界面树 |
| 占用主屏                 | 后台虚拟屏运行, 不占用主屏                                                 |
| 点歪时无提示             | 点击后在截图上显示落点, 提供点击无效、已滑动到底等警告信息                 |


## 亮点

### 用 JS 写脚本操作手机, 更快更省 Token
- AI 通过编写 JavaScript 调用 `ui` 对象，单次推理即可完成"滚动查找 -> 文本校验 -> 点击 -> 等待加载", 大幅减少大模型交互轮次
- 遇到比价凑单、日期推算、文本正则清洗等容易产生幻觉的任务，AI 可直接在 JS 中写算法求精确解后再操作界面

### 专为高成功率打磨的视觉与上下文引擎
- 局部界面变化时自动生成 `diff(+/-/~)` 增量, 兼顾高精度与 tokens 消耗
- 支持按需叠加**屏幕标尺**辅助定位，并在截图中自动**标注 AI 上一次点击落点**, 点歪时模型可直观感知并立即修正

### 真·后台并行, 不独占设备
- 支持虚拟屏，AI 操作时 **不占用主屏**，你可在 AI 干活的同时刷视频、聊天...
- 执行状态可在 Android 16+ 设备 **上岛**，即状态胶囊与状态栏/实时活动 (灵动岛/流体云)，便于在后台查看执行状态

### 拟人化反检测与现代原生体验
- 模拟人类触屏曲线, 支持针对特定敏感应用关闭无障碍节点抓取
- 拥有精美、现代的界面和丝滑流畅的动画，且启动迅速
- 支持远程管理，出门在外也能查看家中设备的 AI 执行状态并下发命令
- 支持 Shizuku 与 Root 两种授权方式, 无 Root 也能轻松运行

### Operator 暴露的工具 (TS 工具文档，JS 执行)

Run async JavaScript to control the Android UI. End the script when you need to see a new screen.
If `ui.observe()` is not called, `<ui>` and a screenshot are automatically provided in the next user
message after execution.
Calling `ui.observe(opts?)` immediately captures the current screen.
Example: `await ui.tap([750, 675]); await ui.wait(2);`

```typescript
type Vec2 = [x: number, y: number]; // normalized 0~999
type KeyInput = "enter" | "back" | string | number; // key name, Android keycode, or combo like "ctrl+c"
type ObserveOpts = {
  /** auto(default): diff(+/-/~) on small change, full on big change. If you want to poll, pass "full" */
  ui?: "auto" | "diff" | "full" | "none"; 
  screenshot?: boolean;
  ruler?: boolean; // draw grid on screenshot to help locating, default false
};
// Invalid arguments, missing node/app, or non-accessible screens throw an Error
// Only `getIdByText` (null), `getIdsByText` ([]), `swipeUntil` (false), `swipeToEdge` (false), and `wait(..., untilText)` (false) return a miss value without throwing.
declare const ui: {
  getIdByText(text: string, exact?: boolean): Promise<number | null>;
  getIdsByText(text: string, exact?: boolean): Promise<number[]>;
  tapNode(id: number, opts?: { count?: number; holdSec?: number; expect?: string }): Promise<void>; // if expect is set, throws if current node text !== expect
  tap(pos: Vec2, opts?: { count?: number; holdSec?: number }): Promise<void>;
  swipe(from: Vec2, to: Vec2, overrideDurationMs?: number): Promise<void>; // omit for auto
  swipeUntil(from: Vec2, to: Vec2, text: string, maxSwipes?: number): Promise<boolean>;
  swipeToEdge(from: Vec2, to: Vec2, maxSwipes?: number): Promise<boolean>; // default maxSwipes = 20
  type(text: string, clear?: boolean): Promise<void>; // clear defaults to true (clears field before typing)
  key(key: KeyInput | KeyInput[]): Promise<void>;
  launch(app: string): Promise<void>;
  forceStop(app: string): Promise<void>;
  openUrl(url: string): Promise<void>;
  getClipboard(): Promise<string>;
  setClipboard(text: string): Promise<void>;
  wait(seconds: number, untilText?: string): Promise<void>; // wait until the keyword appear in <ui>
  observe(opts?: ObserveOpts): Promise<string>;
};
```

### Agent 能用怎样的 JS 代码操作手机

```javascript
const log=[];
let s = await ui.observe({ui:'full'}); log.push(['state now', s.slice(0,300)]);
// go to settings search, type chinese and read back
try{
 await ui.launch("settings"); await ui.wait(1.5);
 const id = await ui.getIdByText("搜索系统设置项");
 await ui.tapNode(id);
 await ui.type("蓝牙");
 await ui.wait(1.2);
 s = await ui.observe({ui:'full'});
 log.push(['after type in search', s.slice(0,400)]);
}catch(e){log.push(['search flow','ERR',e.message]);}
return JSON.stringify(log,null,1);
```

## 快速开始

**前往[Releases](https://github.com/xjyzs/Operator-on-Android/releases)下载符合你设备的 apk**

按照提示配置 **权限** 和 **模型提供商**

回到主页，点击下方的输入框，开始尽情使用吧！

## 常见问题

Q: 为什么 **Shell 权限**无法授予?

A: 此应用需要你的设备 **已 Root**或已安装 **Shizuku** 并激活

Q: 使用什么 **AI API**?

A: 本工具支持 绝大多数 **chat/completions**的 API, 只要模型支持 **视觉**(识图)即可

## 已测试设备

| Android 版本 | 系统                | 系统限制                             |
|--------------|---------------------|--------------------------------------|
| 17           | 原生 Android for PC | 锁屏且关闭屏幕时会黑屏且无法注入触控 |
| 16           | ColorOS 16          | 完美运行                             |
| 15           | HyperOS 2           | 关闭屏幕时会无法注入触控             |
| 10           | HarmonyOS 3         | 无法使用虚拟屏                       |

## Star History

<a href="https://www.star-history.com/?repos=xjyzs%2Foperator-on-android&type=date&legend=top-left">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=xjyzs/operator-on-android&type=date&theme=dark&legend=top-left" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=xjyzs/operator-on-android&type=date&legend=top-left" />
   <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=xjyzs/operator-on-android&type=date&legend=top-left" />
 </picture>
</a>
