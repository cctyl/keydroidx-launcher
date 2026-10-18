package ru.playsoftware.j2meloader.installer.convert;

/**
 * JAR→DEX 转换结果码。
 *
 * 主进程（KeydroidxInstallerDialog）与 :convert 子进程（ConversionService）共用；
 * 每个码对应一条用户可见文案，映射关系见 {@link #messageFor(int)}。
 */
public final class ConversionResultCodes {

    /** 成功，dexPath 有效。 */
    public static final int RESULT_OK = 0;
    /** dx 内存不足（J2ME 应用过大 / 设备内存不足）。 */
    public static final int RESULT_OOM = 1;
    /** 字节码 / 格式错误，无法转换。 */
    public static final int RESULT_DEX_ERROR = 2;
    /** 读写失败（源 JAR 不可读 / 输出不可写）。 */
    public static final int RESULT_IO_ERROR = 3;
    /** 已有任务在跑（或本进程任务已结束待销毁），拒绝新任务。 */
    public static final int RESULT_BUSY = 4;
    /** 用户取消。 */
    public static final int RESULT_CANCELLED = 5;

    private ConversionResultCodes() {
    }

    /**
     * 结果码 → 用户可见文案。
     * OOM 附带「可在更高配置的设备上重试」：同一 JAR 换设备可装，
     * 避免用户误判为 JAR 文件损坏（评审 DP4）。
     */
    public static String messageFor(int resultCode) {
        switch (resultCode) {
            case RESULT_OOM:
                return "应用过大，本机内存不足，无法安装\n可在更高配置的设备上重试";
            case RESULT_DEX_ERROR:
                return "应用文件无法转换";
            case RESULT_IO_ERROR:
                return "安装失败：文件读写错误";
            case RESULT_BUSY:
                return "请等待当前安装完成";
            default:
                return "安装失败";
        }
    }
}
