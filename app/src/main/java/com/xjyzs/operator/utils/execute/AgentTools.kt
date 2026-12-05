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
        mapOf(
            "type" to "function", "function" to mapOf(
                "name" to "ui_js", "description" to """
                    Run async JavaScript to control the Android UI. End the script when you need to see a new screen.
                    If `ui.observe()` is not called, `<ui>` and a screenshot are automatically provided in the next user message after execution.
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
                """.trimIndent(), "parameters" to mapOf(
                    "type" to "object", "properties" to mapOf(
                        "code" to mapOf(
                            "type" to "string",
                            "description" to "Async JavaScript statements to execute."
                        )
                    ), "required" to listOf("code")
                )
            )
        ), fn(
            name = "take_over", desc = "Call the user for help", props = mapOf("reason" to str)
        ), fn(
            name = "finish", desc = "Finish the task", props = mapOf("message" to str)
        )
    )
}
