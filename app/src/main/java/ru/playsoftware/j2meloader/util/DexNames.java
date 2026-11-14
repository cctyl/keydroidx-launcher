package ru.playsoftware.j2meloader.util;

/**
 * 多 dex 产物的命名规则（安装侧分批转换与运行时类加载共用，两边必须一致）：
 * 主 dex 恒为 converted.dex，后续批次依次为 converted2.dex、converted3.dex……
 * <p>
 * 纯字符串逻辑，不依赖 Android API，便于单元测试。
 */
public final class DexNames {
	/**
	 * 主 dex 文件名（不含目录分隔符）。AppUtils 以它的存在性判定应用是否有效，
	 * 因此第 1 批产物必须是它，名字不可变更。
	 */
	public static final String PRIMARY_FILE_NAME = "converted.dex";

	private static final String EXTENSION = ".dex";
	private static final String PRIMARY_BASE =
			PRIMARY_FILE_NAME.substring(0, PRIMARY_FILE_NAME.length() - EXTENSION.length());

	private DexNames() {
	}

	/**
	 * 第 index 批（从 1 开始）的 dex 文件名，不含目录分隔符。
	 * index ≤ 1 时恒为 {@link #PRIMARY_FILE_NAME}。
	 */
	public static String fileName(int index) {
		if (index <= 1) {
			return PRIMARY_FILE_NAME;
		}
		return PRIMARY_BASE + index + EXTENSION;
	}

	/**
	 * 解析 dex 文件名的批次序号：converted.dex → 1，converted2.dex → 2，converted10.dex → 10。
	 * 不是本工程的 dex 产物（converted.dex.conf、res.jar、converted0.dex 等）返回 -1。
	 */
	public static int indexOf(String fileName) {
		if (fileName == null || !fileName.endsWith(EXTENSION)) {
			return -1;
		}
		int digitsEnd = fileName.length() - EXTENSION.length();
		int digitsStart = digitsEnd;
		while (digitsStart > 0 && Character.isDigit(fileName.charAt(digitsStart - 1))) {
			digitsStart--;
		}
		if (!fileName.substring(0, digitsStart).equals(PRIMARY_BASE)) {
			return -1;
		}
		if (digitsStart == digitsEnd) {
			return 1;
		}
		try {
			int index = Integer.parseInt(fileName.substring(digitsStart, digitsEnd));
			return index >= 2 ? index : -1;
		} catch (NumberFormatException e) {
			// 数字段超出 int 范围（如 converted99999999999.dex）：不是本工程的产物
			return -1;
		}
	}
}
