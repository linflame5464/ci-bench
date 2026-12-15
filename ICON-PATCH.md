# myKernelSU —— 官方 KernelSU + 模块 icon 补丁

这是 **官方 [tiann/KernelSU](https://github.com/tiann/KernelSU) 的完整副本**，与官方唯一的差别是：
**模块页面在模块名前显示 icon**（思路取自 `references/MKSU`，但去掉了它"只认 4 个模块"的白名单）。

除 icon 显示外，一切保持官方原样：包名 `me.weishu.kernelsu`、应用名 `KernelSU`、
「检查更新」查的也是官方 release（`AboutScreen` 里的 GitHub 逻辑未改动），
模块更新仍按各模块 `module.prop` 的 `updateJson`。

## 基线

- 基线提交：`6e2a78db`（`fix(kernel): import ANDROID_GKI_VFS_internal namespace for android17-6.18 (#4040)`）
- `git describe`（基线）：`v3.3.1-64-g6e2a78db`
- 远端 `origin` 仍指向 `https://github.com/tiann/KernelSU.git`，补丁在 `main` 上多一个提交。

## icon 的来源（按优先级，任一命中即用）

1. **模块自己带的图标文件**——`module.prop` 里声明的 `webuiIcon`（其次 `actionIcon`，官方文档字段，
   ksud 会解析成绝对路径）；没声明时按约定找模块目录下的 `icon.png` / `icon.webp` / `icon.jpg` /
   `webroot/icon.png`。**任何模块都能用这条**，管理器不需要事先认识它。
   文件在 `/data/adb` 下，靠一次 root shell 扫描 + `SuFile` 读取（列表刷新时只跑一条 `ls`）。
2. 模块**配套 App** 的图标（`PackageManager` + `AppIconCache`），只认下面那张已验证包名表；
3. 模块仓库（registry）里该模块的 `icon`——**任何在官方 registry 里列出的模块都走这条**。
   平时只用已缓存的 catalog；**模块页下拉刷新时会重新拉一次 catalog 并预取全部图标**（见下节）。
4. 管理器内置的项目图标（4 个 PNG，见下）。

四条都没有时**不渲染**，卡片布局不变。

### 图标缓存：**手动刷新**，列表加载不再联网

早期实现是"下拉刷新顺便重拉 catalog + 预取全部图标"，结果每次刷新、安装、卸载模块都要联网，页面明显变慢。
现在改成：

- **列表加载（含下拉刷新、装/卸模块后）只读缓存**：`registryRepo.cachedModuleIcons()`（磁盘上的 catalog
  缓存）→ 更新 `moduleIconUrls`；**不发任何网络请求**。
- 模块页顶栏新增一个**手动按钮**（`Icons.Outlined.Image`，Material/Miuix 两个 UI 都有）：
  `ModuleViewModel.refreshRegistryIcons()` → 重新读 catalog（网络，失败自动退回缓存）→
  `RegistryIconCache.prefetch()` 下载变化的图标 → 更新 `moduleIconUrls` → Toast 报告
  "已更新 N 个图标" / "已是最新" / "获取模块图标失败"。刷新期间按钮换成转圈并禁用。
- `RegistryIconCache` 现在是**两层**：内存 `LruCache<URL, ImageBitmap>`（128 项）+ **磁盘**
  `<cacheDir>/registry-icons/<sha256(url)>.img`。渲染走 `loadCached()`（内存 → 磁盘，永不联网），
  所以**重启后图标照样显示**，且不需要网络。
- **增量**：registry 的图标是内容哈希文件（内容变了 URL 就变），缓存键就是 URL —— 没变的 URL
  直接命中、不发请求；变了的图标是新 URL，自然一次 miss 然后下载替换。
- 拉过一次后 `adb logcat | grep refreshRegistryIcons` 会打印
  `refreshRegistryIcons: 34 new icon(s), 38 registry urls`，可用来确认"只下载了新增的"。
- 模块自带图标（`ModuleIconFiles.discoverPaths`，一条 root `ls`）仍是本地操作，随列表加载自动刷新。
- 缓存版本号 `RegistryIconCache.revision`：手动刷新成功后自增，让**之前解析成"无图标"的行**
  重新解析（URL 没变，不 bump 的话 Compose 不会重跑 `produceState`，新图标就一直不出现）。

### 只作为兜底的内置表（`ModuleIconCatalog`）

这张表**只加图标，不限制范围**：表外的模块照样走第 1、3 条。不做按模块 id 猜包名。

| module id | 配套包名 | 内置图标 |
|---|---|---|
| `zygisk_lsposed` | `org.lsposed.manager` | `ic_module_zygisk_lsposed.png` |
| `zygisk_fusehide` | `io.github.xiaotong6666.fusehide` | `ic_module_zygisk_fusehide.png` |
| `hma_oss_zygisk` | `org.frknkrc44.hma_oss` | `ic_module_hma_oss_zygisk.png` |
| `wekit_zygisk` | `dev.ujjhgtg.wekit` | `ic_module_wekit_zygisk.png` |

### 想让自己的模块显示图标

任选其一（模块重装/重启管理器后生效）：

- 模块根目录放 `icon.png`（或 `icon.webp` / `icon.jpg` / `webroot/icon.png`）；
- 或在 `module.prop` 里加一行 `webuiIcon=icon/icon.png`（相对模块目录，官方字段）。

注意：本机现有模块（NoMount / morphes 产物 / SUSFS / fake_bl 等）**目前都没有任何图标文件**，
也没有声明 `webuiIcon`，所以它们不会凭空出现图标——要么加文件，要么加字段。

## 改动清单（相对官方基线）

新增：

- `manager/app/src/main/java/me/weishu/kernelsu/ui/component/ModuleIcon.kt`（来源判定 + 渲染）
- `manager/app/src/main/java/me/weishu/kernelsu/ui/component/ModuleIconCatalog.kt`（取自 MKSU，改为兜底表）
- `manager/app/src/main/java/me/weishu/kernelsu/ui/util/module/ModuleIconFiles.kt`（模块自带图标的扫描 + root 读取 + 缓存）
- `manager/app/src/main/java/me/weishu/kernelsu/ui/util/module/RegistryIconCache.kt`（registry 图标位图缓存 + 预取，模块页/仓库页共用）
- `manager/app/src/main/res/drawable-nodpi/ic_module_*.png`（4 个，取自 MKSU）
- `.github/workflows/custom-all.yml`：一键构建全部产物（见下节「GitHub Actions」）

修改：

- `data/registry/RegistryClient.kt`：新增 `cachedCatalog()`（只读内存/磁盘缓存，不联网）
- `data/repository/ModuleRepoRepository.kt` + `ModuleRepoRepositoryImpl.kt`：新增 `cachedModuleIcons()`、`refreshModuleIcons()`
- `ui/screen/module/ModuleUiState.kt`：新增 `moduleIconUrls`（registry）与 `moduleIconPaths`（模块自带）
- `ui/viewmodel/ModuleViewModel.kt`：`loadModuleList()` 里填这两个 map；`refreshIcons = true`（下拉刷新）时重拉 catalog 并预取图标
- `ui/screen/module/ModuleMaterial.kt`：`ModuleList`/`ModuleItem` 传两个 map，模块名包一层 `Row` + `ModuleIcon(20.dp)`
- `ui/screen/module/ModuleMiuix.kt`：同上（Miuix 界面）
- `ui/screen/modulerepo/ModuleRepoScreen.kt`：`RepoModuleIcon` 增加可选 `fallback` 参数（默认 `null`，仓库页行为不变），并把图标位图改用 `RegistryIconCache`
- `kernel/Kbuild`：`KSU_EXPECTED_SIZE/HASH` 的**默认值**改成我们的证书（`0x342` / `dbd8bd34…`）。
  这样即使跑上游自己的 CI 或手动编内核，不用额外传参也是我们的签名；命令行仍可用同名变量覆盖。

## GitHub Actions：一键构建全部产物

`.github/workflows/custom-all.yml`（本 fork 新增）：

| 阶段 | 产物 |
|---|---|
| `lkm` | 上游全部 9 个 KMI 的 `kernelsu.ko`（aarch64 + x86_64；android17-6.18 拆成 -kg5 / -kg6 两个代际），显式传我们的 `expected_size/hash` |
| `ksuinit` | aarch64 / x86_64 / riscv64 的 `ksuinit` |
| `ksud` | aarch64 ksud，内嵌上面所有 ko + ksuinit |
| `ksud-extra` | **电脑用的** ksud：`ksud-windows-x86_64.exe`（`x86_64-pc-windows-gnu`）、`ksud-linux-x86_64`、`ksud-linux-aarch64`（musl 静态），同样内嵌 ko + ksuinit |
| `manager` | 把 ksud 放进 `jniLibs`，用仓库 secrets 的 keystore 签 APK；**并核对证书 = `0x342` / `dbd8bd34…`**（不一致直接失败） |
| `twrp` | 每个 KMI 一个 `KernelSU_TWRP_<kmi>.zip`（ksud + 该 KMI 的 ko + APK），另出 `dist-all`（所有 ko + ksud + apk + 全部 zip） |
| `release` | 打 `v*` tag 时把 `dist-all` 挂到 GitHub Release |

触发：

- `workflow_dispatch`：网页手动跑；跑完会**更新固定 tag `nightly` 的 Release**（资源同名覆盖，等价于"夜间构建"）。
- 推 `v*` tag：发正式 Release（该 tag）。
- 推 `nightly` tag（`git tag -f nightly && git push -f mine nightly`）：同上，刷新 nightly 资源。

整条流水线成功后，`cleanup` job 会用 `actions: write` 删掉本 workflow 其它已完成的 run（连同 artifacts），
只留当前这条；失败的 run 也会在下一次成功时被清掉。

仓库 secrets（Settings → Secrets and variables → Actions）：

```
KEYSTORE           # base64 -w 0 manager/key.jks 的结果
KEYSTORE_PASSWORD  # keystore 密码
KEY_ALIAS          # kernelsu
KEY_PASSWORD       # key 密码
```

注意事项：

- 上游自带的 `build-manager.yml`（push 到 main/dev 触发）和 `release.yml`（推 `v*` tag 触发）也会跑。
  只想用我们的流水线：Actions 页面把这两个 workflow **Disable**（站点设置，不改文件，不影响同步上游）。
- 私有仓库消耗 Actions 分钟数（一次全量约 20–40 分钟）；公开仓库免费。
- x86_64 的 ko 一并产出，但没有对应的 TWRP 包（手机用不到）；`dist-all` 里都带着。
- 构建里没有跑 `ksud debug get-sign`（那是 aarch64 二进制，runner 上跑不了），
  改成用 `keytool` 导出 secrets 里的证书和 `0x342` / `dbd8bd34…` 对照 —— 效果等价。

## 官方更新了怎么办

一条命令（fetch + 预览 + rebase）：

```powershell
cd D:\Projects\PhoneModules\KernelSuManager
pwsh tools\sync-upstream.ps1 -Preview   # 只看上游新提交，不动工作区
pwsh tools\sync-upstream.ps1            # 真正 rebase
```

冲突几乎只会出现在这几个文件（我们的 icon 改动都在里面）：
`ModuleMaterial.kt`、`ModuleMiuix.kt`、`ModuleUiState.kt`、`ModuleViewModel.kt`、
`ModuleRepoScreen.kt`。处理原则：**保留上游的新代码，再把我们的 icon 改动重贴上去**
（对照上面「改动清单」），然后 `git add` → `git rebase --continue`；想放弃就 `git rebase --abort`。

rebase 完成后**必须整体重建**（管理器、ksud、ko 必须来自同一提交，否则 uapi/版本对不上）：

```powershell
pwsh tools\rebuild-all.ps1        # 3 个 ko → ksud → release APK → 3 个 TWRP 包
```

然后每台设备刷新的 ko（TWRP 包，或管理器里「直接安装」），再装新 APK。版本号自动跟着 git 走
（`30000 + git rev-list --count`、`git describe`），不需要手改。

重建后建议复核这几件事：

- `ksud debug version` / 管理器首页的内核版本号 = 新的 versionCode；
- `ksud debug get-sign <apk>` 仍是 `0x342` / `dbd8bd34…`（key 没换就不会变）；
- 若上游改了 `kernel/manager/apk_sign.c` 的 `CERT_MAX_LENGTH`（当前 1024），确认我们的证书
  834 字节仍小于它；
- 若上游改了 `kernel/Kbuild` 里 `KSU_EXPECTED_*` 的默认值、或 `userspace/ksud` 的内嵌资源布局，
  按上面「LKM 构建」和「自编 ksud」两节的命令重新跑一遍即可（脚本已经封装）。
- `manager/key.jks`、`manager/key.properties`、`jniLibs/arm64-v8a/libksud.so`、
  `userspace/ksud/bin/aarch64/{ksuinit,*.ko}`、`.build/`、`lkm/` 都是**不入库的本地文件**，
  rebase 不会动它们，但换机器时要自己带走（尤其 keystore，丢了就得重刷内核）。

## 安装到手机：内核只认「官方签名」，这是硬门槛

KernelSU 内核把「管理器 APK 的签名证书」编进了内核（`kernel/manager/apk_sign.c` 的
`EXPECTED_SIZE` / `EXPECTED_HASH`，来自 Kbuild 的 `KSU_EXPECTED_SIZE` / `KSU_EXPECTED_HASH`），
`throne_tracker` 用它把匹配的 App 认作管理器（`is_manager()`）。签名不匹配时：

- `Natives.isManager == false` → 管理器 UI 直接认为 **KernelSU 未安装**（`KsuValidCheck`），
  模块页进不去；
- 内核把 `GET_APP_PROFILE` / `SET_APP_PROFILE` 等 supercall 标成 `only_manager`，
  就算强行进 UI 也调不通。

真机实测（Xiaomi 17 / KMI android16-6.12，KSU LKM）：第一版用 debug 签名装上后界面显示 **「未安装」**。

### ⚠️ 签名证书必须 ≤ 1024 字节（RSA-2048）

`kernel/manager/apk_sign.c` 里写死：

```c
#define CERT_MAX_LENGTH 1024
if (certificate_size != expected_size) return false;
if (certificate_size >  CERT_MAX_LENGTH) { pr_info("cert length overlimit\n"); return false; }
```

所以 **RSA-4096 的证书（1346 字节 = 0x542）会被内核直接拒**（dmesg 里能看到
`KernelSU: cert length overlimit`），即使 hash 完全对得上。必须用 **RSA-2048**（证书 834 字节 = 0x342）。

当前生效的签名（`manager/key.jks`，RSA-2048，CN=KernelSU）：

| 项 | 值 |
|---|---|
| 证书 DER 长度 | `0x342`（834 字节，< 1024 ✓） |
| 证书 sha256 | `dbd8bd34dbaec723f999dd626b5d771a133ad5f75ea278a32721c679858c8d1e` |
| 内核认的官方签名（对照） | `0x33b` / `c371061b19d8c7d7d6133c6a9bafe198fa944e50c1b31c9d8daa8d7f1fc2d2d6` |

重编内核（内置）或 LKM 时传：

```
KSU_EXPECTED_SIZE=0x342
KSU_EXPECTED_HASH=dbd8bd34dbaec723f999dd626b5d771a133ad5f75ea278a32721c679858c8d1e
```

（对应上游 `build-lkm.yml` 的 "expected signature size/hash" 两个 input；内置 KSU 的内核把这两个值
传给 Kbuild 的 `ccflags-y`。改完可用 `ksud debug get-sign <apk>` 复核。）

内核换好之后才能装：

```powershell
adb uninstall me.weishu.kernelsu      # 同包名不同签名，Android 本身也拒绝覆盖
adb install -r manager\app\build\outputs\apk\release\KernelSU_*_release.apk
```

> 注意：**`manager/key.jks` 就是这套设备的身份**。内核里编的 hash、以后升级用的签名都绑它；
> 丢了它就只能再换内核。凭据在同目录 `key.properties`（两者都不入库）。
> 换 key = 必须重编 ko/内核（hash 和 size 都变）。

## LKM（ko）构建与多设备安装

内核是 LKM 形态时的完整链路：**ko 带我们的签名哈希/包名 → 把 ko 写进 init_boot → 重启后我们的
管理器被认作管理器**。

### 构建某个 KMI 的 ko（以 android16-6.12 为例，已实测通过）

```bash
docker run --rm --privileged -v D:/Projects/PhoneModules/KernelSuManager/.build/ksu-lkm:/src \
  -w /src/kernel \
  ghcr.io/ylarod/ddk-min:android16-6.12-20260828 bash -lc "\
    CONFIG_KSU=m CC=clang make \
      KSU_PACKAGE_NAME=me.weishu.kernelsu \
      KSU_EXPECTED_SIZE=0x342 \
      KSU_EXPECTED_HASH=dbd8bd34dbaec723f999dd626b5d771a133ad5f75ea278a32721c679858c8d1e \
    && llvm-strip -d kernelsu.ko"
```

注意两个坑：

- `KernelSuManager/.build/ksu-lkm` 是**构建副本**（整个仓库拷一份，保留 `.git`，Kbuild 靠 git 算版本号；
  不要用 `D:\tmp` 之类 C 盘/临时目录，本项目所有产物都在 `D:\Projects\PhoneModules\KernelSuManager` 下）。
- 本机 checkout 里 `kernel/include/uapi` 在上游是 symlink，Windows 上落盘成文本文件，容器里会报
  `'uapi/app_profile.h' file not found`。在**副本**里把它换成真目录并拷入仓库根 `uapi/*.h`：
  ```powershell
  Remove-Item .build\ksu-lkm\kernel\include\uapi -Force
  New-Item -ItemType Directory .build\ksu-lkm\kernel\include\uapi | Out-Null
  Copy-Item .build\ksu-lkm\uapi\*.h .build\ksu-lkm\kernel\include\uapi\
  ```

编译输出（`Kbuild` 打印，可据此确认打进去的东西）：

```
-- KernelSU version: 32745
-- KernelSU Manager package name: me.weishu.kernelsu
-- KernelSU Manager signature size: 0x342
-- KernelSU Manager signature hash: dbd8bd34...8c8d1e
```

产物校验：`kernelsu.ko` 455 KB，`modinfo` = `vermagic: 6.12.76-4k SMP preempt mod_unload
modversions aarch64`（和设备上能正常加载的 susfs ko 完全一致），`check_symbol` 通过。

### 每台设备的安装顺序

1. 把对应 KMI 的 ko 传到手机（例如 `Download/android16-6.12_kernelsu.ko`）。
2. **官方管理器**（此时它还是被信任的）：安装 → **直接安装（推荐）** → 高级选项 → **使用本地 LKM 文件**
   → 选这个 ko → 安装 → 重启。
3. 重启后内核里跑的是我们的 ko（我们的哈希 + 包名 `me.weishu.kernelsu`），官方管理器会变成「未安装」；
   卸载它，装我们的 `KernelSU_*_release.apk`（同包名）。
4. 我们的管理器即被内核认作管理器 → 模块页 icon 生效。

`ksuinit` 不用我们管：它是官方 ksud 内嵌的（同 commit），boot patch 时自动写入 init_boot。

#### 没有可信管理器时（第一次/刷错之后）——用 adb root 直接刷

管理器还没被信任时，UI 打不开安装页；`su` 仍可用（adb shell 在 allowlist 里），所以可以直接：

```powershell
adb push lkm\android16-6.12_kernelsu.ko /data/local/tmp/
adb shell su -c "/data/adb/ksu/bin/ksud boot-patch -f \
  -m /data/local/tmp/android16-6.12_kernelsu.ko --partition init_boot --backup"
adb reboot
```

`--backup` 会先把原 init_boot 存到 `/data/adb/ksu/ksu_backup_<sha1>`；`-f` 表示直接写分区。
写完重启 → 装我们的 APK（`adb uninstall me.weishu.kernelsu` 再 `adb install`）→ 内核会在
packages.list 变化时重新扫描并给我们的 APK 加冕（dmesg 里能看到
`Found manager base.apk ... is_manager: 1`）。

### 回滚到官方内核模块

在**我们的**管理器里：安装 → 直接安装 → **不要**选本地 LKM。它会用 APK 内嵌的官方 ko
（我们没重编 ksud，libksud.so 里就是官方 ko），重启后官方管理器恢复。

## 本机已完成的实机验证（Xiaomi 17，KMI android16-6.12）

| 项 | 结果 |
|---|---|
| 内核模块 | `kernelsu` LKM 已替换，`ksud debug version` = 32745 |
| 管理器 | `me.weishu.kernelsu` = 我们的 release APK，首页显示 **工作中 / LKM / 自定义** |
| icon 来源 1（`webuiIcon`） | **YukiZygisk**：模块自带 `icon.png` 且 `module.prop` 写了 `webuiIcon=icon.png` → 显示 ✓ |
| icon 来源 2（配套 App） | **HMA-OSS Zygisk** → 显示 HMA-OSS 的 App 图标 ✓ |
| icon 来源 3（registry + 下拉刷新） | **CRecord Evolution** 刷新前没有图标，下拉刷新后拿到了 registry 图标 ✓ |
| 无图标模块 | NoMount / FilterBox / Surfing 等 → 不渲染，卡片布局不变 ✓ |
| 下拉刷新增量 | 冷启动 okhttp 缓存 128 KB → 刷新后 2.2 MB（约 48 个图标），再刷新不再增长 ✓ |

## 已产出的 ko（`KernelSuManager/lkm/`）

| 文件 | KMI | 说明 |
|---|---|---|
| `android16-6.12_kernelsu.ko` | android16-6.12 | Xiaomi 17 已刷入并验证（KernelSU 32745） |
| `android12-5.10_kernelsu.ko` | android12-5.10 | 给第二台设备 |
| `android14-6.1_kernelsu.ko` | android14-6.1 | 给第三台设备 |

三份都带同一组 `KSU_PACKAGE_NAME=me.weishu.kernelsu` / `KSU_EXPECTED_SIZE=0x342` /
`KSU_EXPECTED_HASH=dbd8bd34…`，可以和同一个 APK 配套使用。每个 KMI 一个构建副本
（`.build/ksu-lkm-<kmi>/`，各 55 MB，含 `.git`）。

## 自编 ksud（LKM 内嵌自己的 ko）

官方 APK 里的 `libksud.so` 内嵌的是**官方** ko，所以「直接安装」和 TWRP 包刷进去的都是官方内核模块。
要让 ksud 自带我们的 ko，必须重编它（`rust-embed` 会在编译期把 `userspace/ksud/bin/<arch>/` 打进去）。

### 构建步骤（`tools/build-ksud.sh`，在 Docker 里跑）

1. 把要内嵌的东西放进 `userspace/ksud/bin/aarch64/`：
   - `android12-5.10_kernelsu.ko` / `android14-6.1_kernelsu.ko` / `android16-6.12_kernelsu.ko`（我们编的）
   - `ksuinit`（从**官方 ksud** 里取：`ksud debug extract-binary ksuinit <path>`）
   - `bootctl` / `busybox` / `waitsys`（仓库里本来就有）
2. 用 `ghcr.io/cross-rs/aarch64-linux-android:main` 起容器（自带 NDK），容器内装 rustup 后
   `cargo build --release --target aarch64-linux-android`：
   ```powershell
   docker run --rm -v D:/Projects/PhoneModules/KernelSuManager/myKernelSU:/src \
     -v D:/Projects/PhoneModules/KernelSuManager/tools:/tools:ro -w /src/userspace/ksud \
     ghcr.io/cross-rs/aarch64-linux-android:main bash /tools/build-ksud.sh
   ```
   产物落到 `.build/ksud-custom-aarch64`（约 4.5 MB，`llvm-strip` 后）。
   `KSU_PACKAGE_NAME` 不设就默认 `me.weishu.kernelsu`，版本号取自 git（`ksud -V` 会显示
   `ksud 3.3.1-66-g455079dc (uapi: 6)`）。
3. 替换 `manager/app/src/main/jniLibs/arm64-v8a/libksud.so` 并重编 APK。x86_64/riscv64 的官方
   ksud 已删除（它们内嵌的是官方 ko，留在包里只会造成不一致），所以 APK 现在只带 arm64。

### ⚠️ 自编 ksud 必须是 LF：CRLF 会让**所有模块安装失败**

`userspace/ksud/src/installer.sh`、`src/banner` 是用 `include_str!` 编进二进制的。Windows 工作区
（`core.autocrlf=true`）会把它们检出成 CRLF，编出来的 ksud 在设备上装任何模块都报：

```
sh: umask: line 7: illegal mode: 022
sh: syntax error: unexpected word (expecting "do")
Error: Failed to install module script
```

原因：CRLF 的 `umask 022\r` 被 busybox sh 当成非法 mode，`do\r` 不匹配 `do`；空行变成 `\r` 行。

三处防线（都已生效）：

1. `.gitattributes`：`*.sh text eol=lf`、`banner text eol=lf`；
2. `userspace/ksud/build.rs`：编译前检查这两个文件的 CR，有就直接 panic；
3. `tools/build-ksud.sh`：容器里 `cargo build` 之前先 `sed -i 's/\r$//'` 并断言 `CR=0`
   （日志里会打印 `lf-check: installer.sh 12569 B, CR=0`）。

**一行判据**（ksud 二进制是否干净）：

```python
assert b"umask 022\r\n" not in open("ksud", "rb").read()
```

CI 构建的 ksud 是干净的（Linux runner + LF）；只有本地 Windows 工作区 Docker 构建有风险。
2026-12-01 曾因这个问题让设备上所有模块安装失败，用 CI 产物替换 jniLibs 后恢复。

**验证内嵌是否正确**（真机）：

```bash
adb push .build/ksud-custom-aarch64 /data/local/tmp/ksud-custom
adb shell su -c "chmod 755 /data/local/tmp/ksud-custom; /data/local/tmp/ksud-custom -V"
adb shell su -c "/data/local/tmp/ksud-custom debug extract-binary android16-6.12_kernelsu.ko /tmp/x.ko; sha256sum /tmp/x.ko"
```

sha256 与 `lkm/android*-*_kernelsu.ko` 完全一致即为成功（已实测三份都一致）。
`ksuinit` 同理（608096 B）。

## TWRP 刷机包（`lkm/KernelSU_TWRP_<kmi>.zip`）

一颗 zip 自带：我们的 `ksud`、`kernelsu.ko`（对应 KMI，**仅兜底**）、我们的 `KernelSU.apk`、`update-binary`。

流程：按下面的规则选目标分区（**有 `init_boot` 的机器选 `init_boot`，`android12-*` 除外**）→ 备份到 `/sdcard/KernelSU_backup/`
（留最近 3 份）→ `ksud boot-patch -b <img> --kmi <kmi> -o out`（用 ksud **内置**的 ko；内置里没有
这个 KMI 时才回退 `-m kernelsu.ko`）→ 写回当前槽位 → 重启 → 装 zip 里的 APK。

### 目标分区怎么选（新设备 / init_boot / A/B）

规则和 ksud 自己的 `boot_patch.rs:227-243` 对齐，避免"有 init_boot 的机器被刷到 boot"：

| 条件 | 目标分区 |
|---|---|
| `KMI=android12-*` | **`boot`**（GKI 5.10 时代还没有 init_boot，ksud 里是 `skip_init_boot`） |
| 其它 KMI 且 `init_boot<slot>` 存在 | **`init_boot`**（LKM 放 init_boot 的 ramdisk，`ksuinit` 接管 init） |
| 其它情况 | `boot` |

槽位探测有三级回退（TWRP 里经常拿不到 property）：

1. `getprop ro.boot.slot_suffix`（标准做法）
2. `/proc/cmdline` 里的 `androidboot.slot_suffix=`（TWRP 拿不到 property 时）
3. `getprop ro.boot.slot` → 前面补 `_`

分区路径依次尝试 `/dev/block/by-name`、`/dev/block/bootdevice/by-name`、
`/dev/block/platform/*/by-name`、`/dev/block/platform/*/*/by-name`（TWRP 里常见后两种），
每个路径先试 `名字+slot`，再试不带后缀的名字。都找不到就**中止且不写分区**，日志里会打印
`slot` 和找过的名字。

写回前还有一道保险：`cmp` 比较"补丁后镜像"和"原始镜像"，**完全相同就中止**（说明 ksud
根本没改到 ramdisk，写回去等于没装，还会顶掉 slot 里的其它东西）。

### ⚠️ 为什么不要传 `-m`：管理器首页的「自定义」标记

`boot_patch.rs:683`：

```rust
let bundled_lkm = (!no_install).then_some(kmod.is_none());
```

也就是 **`bundled=1` 只在"用 ksud 内置 ko"时写入**。内核 `init.c` 把它当模块参数
（`module_param_named(bundled, ...)`），`dispatch.c` 再把 `KSU_GET_INFO_FLAG_BUNDLED` 报给管理器；
管理器 `HomeUiState.showCustomLkmBadge = lkmMode && !isLkmBundled` → **不带 BUNDLED 就显示「自定义」**。

| 刷入方式 | bunded | 首页标记 |
|---|---|---|
| 管理器「直接安装」（不选 ko） | 1 | 无 |
| TWRP 包 / PC 上 `ksud boot-patch -m <ko>` | 0 | **自定义** |
| PC 上 `ksud boot-patch`（不传 `-m`） | 1 | 无 |

所以 TWRP 的 `update-binary` 和 PC 上的用法都**不要传 `-m`**；包里的 `kernelsu.ko` 只在
"内置 ko 没有该 KMI" 时才会被用到（那时才会出现「自定义」，属于预期）。

安全守卫：`uname -r` 必须匹配该包的 KMI 前缀（`5.10.` / `6.1.` / `6.12.`），否则**直接中止、不写分区**；
日志写到 `/sdcard/KernelSU_backup/ksu_twrp_<时间>.log`。

生成（`tools/make-twrp-zip.ps1`，用 python zipfile 写 unix 权限位，`update-binary`/`ksud` 为 0755）：

```powershell
pwsh tools/make-twrp-zip.ps1 -Kmi android12-5.10 -KernelPrefix "5.10." `
  -KoPath lkm/android12-5.10_kernelsu.ko `
  -ApkPath myKernelSU/manager/app/build/outputs/apk/release/KernelSU_*_release.apk `
  -KsudPath .build/ksud-custom-aarch64
```

> Docker 用默认位置（C 盘）：数据盘是 `C:\Users\<user>\AppData\Local\Docker\wsl\disk\docker_data.vhdx`。
> 之前为了省 C 盘空间做过「把 vhdx 放 D 盘 + C 盘 junction 指回去」的方案，已废弃——Docker Desktop
> 更新后不会保留这种配置，每次都要重做，不划算；现在 C 盘容量够，直接用默认位置。

## 本地构建（Windows）

1. `libksud.so`：`manager/app/src/main/jniLibs/<abi>/libksud.so` 必须存在（官方仓库不带）。
   最省事的办法是从**已装的官方管理器**里抠：
   `unzip <base.apk> "lib/*/libksud.so"`，或按官方流程 `just build_manager`（要 Rust + cargo-ndk）。
2. `manager/app/src/main/cpp/uapi` 在上游是 **symlink**（指向仓库根 `uapi/`）。本机 Git 没开
   symlink（`core.symlinks=false`），所以它落盘成了文本文件，C++ 会报 `'uapi/ksu.h' file not found`。
   临时替换成 junction 即可（不需要管理员）：
   ```powershell
   $p="manager\app\src\main\cpp\uapi"; Remove-Item $p -Force
   New-Item -ItemType Junction -Path $p -Target "$PWD\uapi"
   # 构建结束后： cmd /c rmdir $p ; 再把文件内容写回 "../../../../../uapi"
   ```
   或者开启 Windows 开发者模式后 `git config core.symlinks true` 重新 checkout 该路径。
3. 构建（JDK 25 + Android SDK）：
   ```powershell
   cd manager
   .\gradlew.bat :app:assembleRelease --no-daemon `
     -PKEYSTORE_FILE=<abs>\manager\key.jks -PKEYSTORE_PASSWORD=<见 key.properties> `
     -PKEY_ALIAS=kernelsu -PKEY_PASSWORD=<见 key.properties>
   ```
   产物：`manager/app/build/outputs/apk/release/KernelSU_v3.3.1-65-gee0b5d5a_32745-release.apk`
   （版本号来自 git：`30000 + rev-list --count` / `git describe`）。
4. 已做过验证：`compileDebugKotlin`、`assembleDebug`、`assembleRelease`（含 R8）均通过。
