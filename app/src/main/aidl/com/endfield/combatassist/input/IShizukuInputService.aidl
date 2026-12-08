package com.endfield.combatassist.input;

interface IShizukuInputService {
    boolean injectTouch(int slot, int actionKind, float px, float py);
    void releaseAll();
    boolean grantAppOps(String packageName);
    void destroy();
}
