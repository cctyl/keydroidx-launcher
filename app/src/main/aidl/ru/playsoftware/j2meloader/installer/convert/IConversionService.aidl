package ru.playsoftware.j2meloader.installer.convert;

import ru.playsoftware.j2meloader.installer.convert.IConversionCallback;

/**
 * JAR→DEX 转换服务接口（运行于 :convert 独立进程）。
 *
 * 约定：
 * - 单任务模型：同一时刻只接受一个转换任务，忙时 convert() 直接回 RESULT_BUSY；
 * - convert() 立即返回，dx 在服务内部单线程执行，结果经 callback 异步送达；
 * - 主进程死亡感知：服务端对 callback 做 linkToDeath，主进程意外死亡时自杀释放内存。
 */
interface IConversionService {

    /** 提交转换任务。立即返回，结果经 callback 异步送达。 */
    void convert(String jarPath, String dexOutputPath, IConversionCallback cb);

    /**
     * 请求中止当前任务（用户取消）。
     * dx 同步不可中断，服务端收到后直接终止本进程以立即释放内存
     * （Dalvik 堆只涨不缩，结束的任务必须连带进程一起销毁）。
     */
    void cancel();
}
