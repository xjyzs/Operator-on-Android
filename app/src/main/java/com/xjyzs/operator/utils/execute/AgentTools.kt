package com.xjyzs.operator.utils.execute

object AgentTools {
    private val str = mapOf("type" to "string")

    private fun fn(
        name: String,
        desc: String,
        props: Map<String, Any> = emptyMap(),
        required: List<String> = props.keys.toList()
    ) = mapOf(
        "type" to "function", "function" to mapOf(
            "name" to name, "description" to desc, "parameters" to mapOf(
                "type" to "object", "properties" to props, "required" to required
            )
        )
    )

    val all = listOf(
        fn(
            name = "ui_js", desc = """
                    Run async JavaScript to control Android UI and process data. The `return` value is sent back as tool output.
                    All top-level variables and functions persist across calls—reuse them directly without redefining.
                    If `ui.observe()` is not called, `<ui>` and a screenshot are automatically provided in the next user message after execution.
                    Calling `ui.observe(opts?)` immediately captures the current screen.
                    Example: 
                    ```js
                    // Call 1: define state & helpers, batch actions
                    var items = [];
                    function addPrice(s) { items.push(parseFloat(s.replace(/[^\d.]/g, "")) || 0); }
                    for (const id of await ui.getIdsByText("$")) {
                      await ui.tapNode(id);
                      addPrice(await ui.observe({ ui: "diff", screenshot: false }));
                    }
                    return items.length;
                    // Call 2: reuse existing functions & variables directly
                    addPrice(await ui.observe({ ui: "diff", screenshot: false }));
                    return { count: items.length, total: items.reduce((a, b) => a + b, 0) };
                    ```
                    ```typescript
                    type Vec2 = [x: number, y: number]; // normalized 0~999
                    type KeyInput = "enter" | "back" | string | number; // key name, Android keycode, or combo like "ctrl+c"
                    type ObserveOpts = {
                      /** auto(default): diff(+/-/~) on small change, full on big change. If you want to poll, pass `full`. Passing `none` returns no tree */
                      ui?: "auto" | "diff" | "full" | "none"; 
                      screenshot?: boolean;
                      ruler?: boolean; // draw grid on screenshot to help locating, default false
                    };
                    // Node/text APIs (`getIdByText`, `getIdsByText`, `tapNode`, `swipeUntil`, `wait(..., untilText)`) query `<ui>` only (not OCR).
                    // Miss returns: getIdByText->null, getIdsByText->[], swipeUntil/swipeToEdge/wait(...,untilText)->false. Others throw Error.
                    declare const ui: {
                      getIdByText(text: string, exact?: boolean): Promise<number | null>;
                      getIdsByText(text: string, exact?: boolean): Promise<number[]>;
                      tapNode(id: number, opts?: { count?: number; holdSec?: number; expect?: string }): Promise<void>; // if expect is set, throws if current node text !== expect
                      tap(pos: Vec2, opts?: { count?: number; holdSec?: number }): Promise<void>;
                      swipe(from: Vec2, to: Vec2, overrideDurationMs?: number): Promise<void>; // The agent calculates the best overrideDurationMs. Do not pass it if unnecessary
                      swipeUntil(from: Vec2, to: Vec2, text: string, maxSwipes?: number): Promise<boolean>;
                      swipeToEdge(from: Vec2, to: Vec2, maxSwipes?: number): Promise<boolean>; // default maxSwipes = 20
                      type(text: string, clear?: boolean): Promise<void>; // clear defaults to true (clears field before typing)
                      key(key: KeyInput | KeyInput[]): Promise<void>;
                      launch(app: string): Promise<void>;
                      forceStop(app: string): Promise<void>;
                      openUrl(url: string): Promise<void>;
                      getClipboard(): Promise<string>;
                      setClipboard(text: string): Promise<void>;
                      wait(seconds: number, untilText?: string): Promise<boolean>; // wait until the keyword appear in <ui>
                      observe(opts?: ObserveOpts): Promise<string>; // the screen as <ui opts="full|diff|none">...</ui>; none returns no tree
                    };
                    ```
                """.trimIndent(), props = mapOf(
                "code" to mapOf(
                    "type" to "string", "description" to "Async JavaScript statements to execute."
                )
            )
        ), fn(
            name = "take_over", desc = "Call the user for help", props = mapOf("reason" to str)
        ), fn(
            name = "finish", desc = "Finish the task", props = mapOf("message" to str)
        )
    )
}
