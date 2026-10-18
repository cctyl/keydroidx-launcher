package ru.playsoftware.j2meloader.installer.convert;

import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.RemoteException;

import java.io.FileNotFoundException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.cctyl.nokia.common.log.KeydroidxLog;
import ru.woesss.j2me.installer.AppInstaller;

/**
 * JAR→DEX 转换服务，运行在 {@code :convert} 独立进程。
 *
 * <p>设计要点（详见 docs/JAR安装独立转换进程方案设计.md §4 与 §11 评审结论）：
 * <ul>
 * <li><b>爆炸半径隔离</b>：dx 转换是内存大户（500KB JAR 可膨胀到百 MB 堆），
 *     在本进程内 OOM/崩溃只表现为 {@code RESULT_*} 错误码，主进程（桌面）永不闪退；</li>
 * <li><b>单任务模型</b>：安装弹窗本就互斥，本进程只接受一个任务，忙时直接回 {@code RESULT_BUSY}；</li>
 * <li><b>用完即毁</b>：Dalvik 堆只涨不缩（实机测量：一次失败的转换会把堆永久撑大），
 *     任务结束（成功/失败/取消/客户端死亡）后必须销毁整个进程，禁止复用；
 *     客户端 unbind 后若只靠系统回收，128MB 空堆会占着物理内存等 LMK，
 *     低内存设备上 LMK 可能转而去杀前台桌面——所以主动 killProcess；</li>
 * <li><b>不接触主进程状态</b>：无 DB、无 UI，只收两个绝对路径参数（评审问题 9/10：
 *     tmpDir 创建、JAR 下载与 JAD 校验均已在主进程 bindService 之前完成）。</li>
 * </ul>
 *
 * <p>日志规范（AGENTS.md）：转换开始/成功/耗时用 i；dx OOM、格式错误是预期内的输入问题，
 * 必须用 w（不得用 e，避免计入服务端每日 20 次上报配额）；绑定/回调等程序自身缺陷用 e。
 */
public class ConversionService extends Service {

	private static final String TAG = "Convert";

	/**
	 * 任务结束后延迟销毁进程的余量（ms）。
	 * oneway 回调在 transact 返回时已写入 binder 驱动，留 1s 仅是防御性余量。
	 */
	private static final long DESTROY_DELAY_MS = 1000L;

	private final ExecutorService executor = Executors.newSingleThreadExecutor();
	private final Handler handler = new Handler(Looper.getMainLooper());

	/** 是否已接受过任务：本进程一生只跑一个转换，结束后整体销毁（AtomicBoolean 防 binder 并发）。 */
	private final java.util.concurrent.atomic.AtomicBoolean taskAccepted =
			new java.util.concurrent.atomic.AtomicBoolean(false);

	/** 主进程（客户端）死亡感知：立即自杀，不留占着大堆的僵尸转换进程。 */
	private final IBinder.DeathRecipient clientDeathRecipient = () -> {
		KeydroidxLog.i(TAG, "主进程已死亡，转换进程自杀释放内存");
		Process.killProcess(Process.myPid());
	};

	private final IConversionService.Stub binder = new IConversionService.Stub() {

		@Override
		public void convert(String jarPath, String dexOutputPath, IConversionCallback cb)
				throws RemoteException {
			if (!taskAccepted.compareAndSet(false, true)) {
				KeydroidxLog.w(TAG, "已有任务在跑或本进程待销毁，拒绝新任务（BUSY）");
				notifyResult(cb, ConversionResultCodes.RESULT_BUSY, null, null);
				return;
			}
			try {
				cb.asBinder().linkToDeath(clientDeathRecipient, 0);
			} catch (RemoteException e) {
				// 客户端已死：无投递目标，直接销毁进程（评审问题 3：不留僵尸子进程）
				KeydroidxLog.w(TAG, "注册死亡通知失败（客户端已死）: " + e.getMessage());
				Process.killProcess(Process.myPid());
				return;
			}
			KeydroidxLog.i(TAG, "接受转换任务: " + jarPath);
			executor.execute(() -> runConversion(jarPath, dexOutputPath, cb));
		}

		@Override
		public void cancel() {
			// dx 的 Main.main 同步不可中断，cancel 无法温和停止；
			// 直接终止进程立即释放内存（:midlet 挂机键场景同款模式）。
			// 客户端已置 userCancelled 标志，随后的 onServiceDisconnected 不会误报错误。
			KeydroidxLog.i(TAG, "收到取消请求，转换进程自杀释放内存");
			Process.killProcess(Process.myPid());
		}
	};

	@Override
	public IBinder onBind(Intent intent) {
		return binder;
	}

	@Override
	public void onDestroy() {
		executor.shutdownNow();
		super.onDestroy();
	}

	/** 在单线程 executor 上执行纯 dx 段，结束后把结果回传主进程并销毁本进程。 */
	private void runConversion(String jarPath, String dexOutputPath, IConversionCallback cb) {
		long start = System.currentTimeMillis();
		KeydroidxLog.i(TAG, "转换开始: " + jarPath);
		int resultCode;
		String dexPath = null;
		String errorMessage = null;
		// dx 把 worker 线程的 OOM 打印到 System.err 后包装成 IOException 抛出（实机验证：
		// "Uncaught translation error: ...OutOfMemoryError, 2 errors; aborting" → Main.main 抛 IOException），
		// 异常类型区分不了 OOM 与格式错误；这里临时接管 System.err 捕获 dx 的输出用于归类。
		java.io.ByteArrayOutputStream dxErrBuf = new java.io.ByteArrayOutputStream();
		java.io.PrintStream oldErr = System.err;
		try {
			System.setErr(new java.io.PrintStream(dxErrBuf, true, "UTF-8"));
		} catch (Exception e) {
			// 编码名不受支持等极端情况：放弃捕获，按异常类型兜底分类（预期内降级，记 w）
			KeydroidxLog.w(TAG, "接管 System.err 失败: " + e.getMessage());
		}
		try {
			AppInstaller.convertDexOnly(jarPath, dexOutputPath);
			resultCode = ConversionResultCodes.RESULT_OK;
			dexPath = dexOutputPath;
			KeydroidxLog.i(TAG, "转换成功，耗时 " + (System.currentTimeMillis() - start) + "ms");
		} catch (Throwable t) {
			// 预期内的输入问题（J2ME 应用不规范/低端机内存不足），一律 w 不用 e：
			// 不落 pending_report 标记，不消耗服务端每日上报配额（评审 §11.4 问题 2）
			if (t instanceof OutOfMemoryError) {
				resultCode = ConversionResultCodes.RESULT_OOM;
				errorMessage = t.getClass().getSimpleName();
				KeydroidxLog.w(TAG, "dx 内存不足（应用过大或本机堆不足），耗时 "
						+ (System.currentTimeMillis() - start) + "ms", t);
			} else if (t instanceof FileNotFoundException) {
				resultCode = ConversionResultCodes.RESULT_IO_ERROR;
				errorMessage = t.getMessage();
				KeydroidxLog.w(TAG, "源 JAR 不可读: " + t.getMessage(), t);
			} else if (isDxOom(dxErrBuf)) {
				// dx 内部 worker OOM 后以 IOException 收场，按 stderr 输出归类为 OOM
				// （实机：低端机装大 JAR 的高频失败路径，文案必须引导「内存不足」而非「文件损坏」）
				resultCode = ConversionResultCodes.RESULT_OOM;
				errorMessage = "dx worker OutOfMemoryError";
				KeydroidxLog.w(TAG, "dx worker 线程内存不足（应用过大或本机堆不足），耗时 "
						+ (System.currentTimeMillis() - start) + "ms", t);
			} else {
				// dx 的其余失败（格式错误、转换中止）均以 IOException 抛出
				resultCode = ConversionResultCodes.RESULT_DEX_ERROR;
				errorMessage = t.getMessage();
				KeydroidxLog.w(TAG, "dex 转换失败，耗时 "
						+ (System.currentTimeMillis() - start) + "ms", t);
			}
		} finally {
			if (System.err != oldErr) {
				System.setErr(oldErr);
			}
		}
		notifyResult(cb, resultCode, dexPath, errorMessage);
		destroyProcessSoon();
	}

	/** 判断 dx 的 stderr 输出里是否出现过 OutOfMemoryError（worker 线程 OOM 的唯一可观测痕迹）。 */
	private static boolean isDxOom(java.io.ByteArrayOutputStream dxErrBuf) {
		String dxOutput = dxErrBuf.toString();
		return dxOutput.contains("OutOfMemoryError") || dxOutput.contains("memory exhausted");
	}

	/** 回传结果（oneway，失败仅记 w——客户端死亡场景已由 linkToDeath 覆盖）。 */
	private void notifyResult(IConversionCallback cb, int resultCode, String dexPath,
			String errorMessage) {
		try {
			cb.onResult(resultCode, dexPath, errorMessage);
		} catch (RemoteException e) {
			KeydroidxLog.w(TAG, "回传转换结果失败（客户端可能已死亡）: " + e.getMessage());
		}
	}

	/**
	 * 延迟销毁进程：Dalvik 堆只涨不缩，任务结束必须连带进程一起销毁；
	 * 延迟 1s 仅是确保 oneway 回调完成投递的防御性余量。
	 */
	private void destroyProcessSoon() {
		handler.postDelayed(() -> {
			stopSelf();
			Process.killProcess(Process.myPid());
		}, DESTROY_DELAY_MS);
	}
}
