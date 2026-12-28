package ru.playsoftware.j2meloader.util;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * 多 dex 命名规则测试：安装侧（分批转换写盘）与运行时（MicroLoader 扫描拼接）共用本规则，
 * 两边一旦不一致就会出现「装得上、起不来」，故单独覆盖。
 */
public class DexNamesTest {

	@Test
	public void fileName_primaryIsConvertedDex() {
		assertEquals("converted.dex", DexNames.fileName(1));
		assertEquals("converted.dex", DexNames.fileName(0));
		assertEquals("converted.dex", DexNames.fileName(-3));
	}

	@Test
	public void fileName_batchesUseNumericSuffix() {
		assertEquals("converted2.dex", DexNames.fileName(2));
		assertEquals("converted3.dex", DexNames.fileName(3));
		assertEquals("converted10.dex", DexNames.fileName(10));
	}

	@Test
	public void indexOf_parsesOwnProducts() {
		assertEquals(1, DexNames.indexOf("converted.dex"));
		assertEquals(2, DexNames.indexOf("converted2.dex"));
		assertEquals(12, DexNames.indexOf("converted12.dex"));
	}

	@Test
	public void indexOf_rejectsForeignFiles() {
		assertEquals(-1, DexNames.indexOf(null));
		assertEquals(-1, DexNames.indexOf("converted.dex.conf"));
		assertEquals(-1, DexNames.indexOf("res.jar"));
		assertEquals(-1, DexNames.indexOf("converted0.dex"));
		assertEquals(-1, DexNames.indexOf("converted.dex.bak"));
		assertEquals(-1, DexNames.indexOf("classes.dex"));
		assertEquals(-1, DexNames.indexOf("2.dex"));
		assertEquals(-1, DexNames.indexOf("converted99999999999.dex"));
	}

	@Test
	public void roundTrip_everyIndexMapsBack() {
		for (int index = 1; index <= 64; index++) {
			assertEquals(index, DexNames.indexOf(DexNames.fileName(index)));
		}
	}
}
