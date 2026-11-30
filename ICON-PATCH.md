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
3. 模块仓库（registry）里该模块的 `icon`——**任何在官方 registry 里列出的模块都走这条**，
   只用已缓存的 catalog，绝不为此单独联网；
4. 管理器内置的项目图标（4 个 PNG，见下）。

四条都没有时**不渲染**，卡片布局不变。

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
- `manager/app/src/main/res/drawable-nodpi/ic_module_*.png`（4 个，取自 MKSU）

修改：

- `data/registry/RegistryClient.kt`：新增 `cachedCatalog()`（只读内存/磁盘缓存，不联网）
- `data/repository/ModuleRepoRepository.kt` + `ModuleRepoRepositoryImpl.kt`：新增 `cachedModuleIcons()`
- `ui/screen/module/ModuleUiState.kt`：新增 `moduleIconUrls`（registry）与 `moduleIconPaths`（模块自带）
- `ui/viewmodel/ModuleViewModel.kt`：`loadModuleList()` 里填这两个 map（`ModuleIconFiles.discoverPaths` 一次 root 扫描）
- `ui/screen/module/ModuleMaterial.kt`：`ModuleList`/`ModuleItem` 传两个 map，模块名包一层 `Row` + `ModuleIcon(20.dp)`
- `ui/screen/module/ModuleMiuix.kt`：同上（Miuix 界面）
- `ui/screen/modulerepo/ModuleRepoScreen.kt`：`RepoModuleIcon` 增加可选 `fallback` 参数（默认 `null`，仓库页行为不变），供 `ModuleIcon` 做回退

## 官方更新了怎么办

```powershell
cd D:\Projects\PhoneModules\KernelSuManager\myKernelSU
git fetch origin
git rebase origin/main        # icon 提交会自动重放到新基线上
```

冲突几乎只会出现在 `ModuleMaterial.kt` / `ModuleMiuix.kt` 的模块名渲染处 ——
按上面「改动清单」重贴即可。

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
| 内核模块 | `kernelsu` LKM 已替换，`ksud debug version` = **32745** |
| 管理器 | `me.weishu.kernelsu` = 我们的 release APK（versionCode 32745），首页显示 **工作中 / LKM / 自定义** |
| icon 来源 1（`webuiIcon`） | **YukiZygisk**：模块自带 `icon.png` 且 `module.prop` 写了 `webuiIcon=icon.png` → 显示 ✓ |
| icon 来源 2（配套 App） | **HMA-OSS Zygisk** → 显示 HMA-OSS 的 App 图标 ✓ |
| 无图标模块 | NoMount / FilterBox / CRecording / Surfing 等 → 不渲染，卡片布局不变 ✓ |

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
