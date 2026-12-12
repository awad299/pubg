package com.zoronext.noroot.perf;

// واجهة Shizuku User Service — تنفيذ أوامر shell بمستوى ADB بدون روت
interface ICmd {
    String run(String cmd);
}
