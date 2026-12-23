package moe.ouom.neriplayer.mod.sandbox;

import moe.ouom.neriplayer.mod.sandbox.IModHost;
import moe.ouom.neriplayer.mod.sandbox.ParcelText;

/** oneway：主进程永远不等隔离进程，隔离进程卡死也不会拖住播放器 */
oneway interface IModSandbox {
    /** files 是能互相引用的文件，单个脚本的模组为空 */
    void start(String modId, in ParcelText boot, in List<ParcelText> scripts, in @nullable ParcelText files, IModHost host);
    void deliver(String modId, String type, in ParcelText payload);
    void stop(String modId);
}
