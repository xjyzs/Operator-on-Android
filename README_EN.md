# Operator - An AI Agent That Operates Your Phone in the Background

![Build Status](https://img.shields.io/github/actions/workflow/status/xjyzs/operator-on-android/.github/workflows/android.yml?style=flat-square)

[简体中文](README.md) | **English**

## Control your phone via AI-generated code, unlocking its full execution potential

## What It Can Do

| Using JS scripts to assist UI decision-making                                                                       | Prompt: Find today's trending repos on GitHub and save them to a .md file using MT Manager                          |
|---------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------|
| <img height="480" alt="JS" src="https://github.com/user-attachments/assets/a79bd854-5f92-406a-9264-ccbd6fe0e8f5" /> | <img height="360" alt="UI" src="https://github.com/user-attachments/assets/8c1824ae-afcf-4456-86db-b9e1e6b0c643" /> |

## UI Showcase

| Virtual Display Live Preview & Takeover                                                                                                                  | Chat UI & Dynamic Island Notifications                                                                                                                  | Model Configuration & Predictive Back Gesture                                                                                                                  |
|----------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------|
| <img height="360" alt="Virtual Display Live Preview & Takeover" src="https://github.com/user-attachments/assets/8afcf64b-8b3c-4a52-bca3-9b9476fda191" /> | <img height="360" alt="Chat UI & Dynamic Island Notifications" src="https://github.com/user-attachments/assets/ceb11b54-28f3-4c46-8b94-5df23936db3d" /> | <img height="360" alt="Model Configuration & Predictive Back Gesture" src="https://github.com/user-attachments/assets/f6b9019a-444f-43c6-9ec1-2f0b592c3e3b" /> |

## Traditional Vision-Only Agents vs. Operator

| Traditional Vision-Only Agents  | Operator                                                                                                                                 |
|---------------------------------|------------------------------------------------------------------------------------------------------------------------------------------|
| One screenshot, one action/turn | Writes complex JS scripts to inspect layouts, execute multi-step actions, and selectively return screenshots & UI trees in a single turn |
| Occupies the main screen        | Runs on a background virtual display without interrupting your main screen                                                               |
| No feedback on missed taps      | Marks tap coordinates on screenshots and warns on ineffective taps, scroll bounds, etc.                                                  |

## Highlights

### Code-Driven UI Automation: Faster & More Token-Efficient

- By writing JavaScript against the `ui` object, the AI can complete
  `scroll & find -> verify text -> tap -> wait for load` in a single inference pass, drastically
  cutting down LLM round-trips.
- For hallucination-prone tasks like price comparison, cart optimization, date calculation, or regex
  text cleanup, the AI computes exact results in JS before interacting with the UI.

### Vision & Context Engine Built for High Success Rates

- Automatically generates `diff(+/-/~)` patches for partial UI changes, balancing high accuracy with
  token efficiency.
- Supports on-demand **screen ruler** overlays for precise positioning and automatically **marks the
  AI's last tap coordinates** on screenshots so the model can visually spot and correct mis-taps
  immediately.

### True Background Parallelism Without Hogging Your Device

- Virtual display support keeps the AI **off your main screen**—keep watching videos or chatting
  while the agent gets things done in the background.
- Displays execution status via Android 16+ **Live Updates** (status pills / Dynamic Island / Fluid
  Cloud) so you can easily track progress from the status bar.

### Human-Like Anti-Detection & Modern Native Experience

- Simulates human touch curves and supports disabling accessibility node scraping for specific
  sensitive apps.
- Features a polished, modern UI with silky-smooth animations and fast startup.
- Supports remote management, letting you monitor task status and send commands to devices at home
  while on the go.
- Supports both **Shizuku** and **Root** authorization—runs effortlessly without root.

### Exposed Tools (TS Definitions, Executed in JS)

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

### Example JS Script Generated by the Agent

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

## Quick Start

**Download the APK for your device
from [Releases](https://github.com/xjyzs/Operator-on-Android/releases).**

Follow the prompts to configure **Permissions** and your **Model Provider**.

Return to the home screen, tap the input box at the bottom, and start automating!

## FAQ

Q: Why can't **Shell permission** be granted?

A: This app requires your device to be **rooted** or have **Shizuku** installed and running.

Q: Which **AI APIs** are supported?

A: It supports most **chat/completions** APIs, as long as the model supports **vision** (image
input).

## Tested Devices

| Android Version | OS / ROM             | Limitations                                                     |
|-----------------|----------------------|-----------------------------------------------------------------|
| 17              | Stock Android for PC | Black screen and touch injection fails when locked & screen off |
| 16              | ColorOS 16           | Works flawlessly                                                |
| 15              | HyperOS 2            | Touch injection fails when screen is off                        |
| 10              | HarmonyOS 3          | Virtual display not supported                                   |

## Star History

<a href="https://www.star-history.com/?repos=xjyzs%2Foperator-on-android&type=date&legend=top-left">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=xjyzs/operator-on-android&type=date&theme=dark&legend=top-left" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=xjyzs/operator-on-android&type=date&legend=top-left" />
   <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=xjyzs/operator-on-android&type=date&legend=top-left" />
 </picture>
</a>
