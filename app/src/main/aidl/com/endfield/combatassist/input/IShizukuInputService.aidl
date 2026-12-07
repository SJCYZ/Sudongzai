package com.endfield.combatassist.input;

interface IShizukuInputService {
    boolean injectTouch(int slot, int actionKind, float px, float py);
    void releaseAll();
    void destroy();
}
