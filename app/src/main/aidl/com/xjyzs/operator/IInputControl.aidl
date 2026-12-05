package com.xjyzs.operator;

interface IInputControl {
    boolean ping();

    void downSync(int x, int y, int displayId);
    void moveSync(int x, int y, int displayId);
    void upSync(int x, int y, int displayId);
    void pressImeAction(int displayId);
    void pasteShortcut(int displayId);
    void pressKey(int keyCode, int displayId);
    void pressKeyCombo(in int[] keyCodes, int displayId);
    String getClipboardText();
    void setClipboardText(String text);

    int createVirtualDisplay(in Surface surface, int width, int height, int densityDpi);
    void setVirtualDisplaySurface(int displayId, in Surface surface);
    void moveAppToDisplay(String packageName, int displayId);
    void setSize(int width, int height);
    ParcelFileDescriptor captureScreen(int displayId);
    void releaseVirtualDisplay(int displayId);

    long getUidRxBytes(int uid);

    void exit();
}