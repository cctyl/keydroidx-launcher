package ru.playsoftware.j2meloader.installer.convert;

/**
 * 转换结果回调（oneway：不阻塞转换进程的 binder 线程）。
 *
 * 结果码取值见 {@link ConversionResultCodes}。
 * 结果以先到者为准：主进程收到 disconnect 或超时后，本回调的迟到结果会被忽略。
 */
oneway interface IConversionCallback {

    /**
     * 转换结果。
     *
     * @param resultCode   结果码（ConversionResultCodes.RESULT_*）
     * @param dexPath      RESULT_OK 时为生成的 dex 绝对路径，其余为 null
     * @param errorMessage 失败时的技术性描述（仅用于日志定位，不直接展示给用户）
     */
    void onResult(int resultCode, String dexPath, String errorMessage);
}
