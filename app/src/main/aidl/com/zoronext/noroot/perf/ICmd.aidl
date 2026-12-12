package com.zoronext.noroot.perf;

interface ICmd {
    String run(String cmd);
    byte[] readMemRegion(int pid, long addr, int len);
    String readMapsRanges(int pid);
}
