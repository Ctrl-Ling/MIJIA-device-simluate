/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 10:53:54 +08:00
 *
 * 把米家 APK 自带的型号目录（assets/device_config/plugin_config_cn-zh_cn）
 * 抽成「型号 → 中文名」两列文本，gzip 后给运行时用：
 * app/src/main/assets/catalog/names.bin
 *
 * 为什么单独存一份：扫描页落库时只有型号（SSID 里换回点号），中文名要从米家自己的
 * 目录里取；catalog.bin 是给「型号库」界面用的，构建时那份 APK 较旧（新机型不在里面），
 * 所以名字表用当前这版米家 APK 现抽一份，跟米家「手动添加设备」列的名字完全一致。
 *
 * 格式：每行 `model<TAB>name`，TAB 不会出现在型号/名字里，读的时候 indexOf 一次就够。
 *
 * 用法：node tools/gen_names.mjs [apk路径]
 */
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import { execFileSync } from 'node:child_process';

const APK = process.argv[2] || 'hookapk/mijia_11.10.703.apk';
const OUT = 'app/src/main/assets/catalog/names.bin';

const raw = execFileSync('unzip', ['-p', APK, 'assets/device_config/plugin_config_cn-zh_cn'],
    { maxBuffer: 256 * 1024 * 1024 }).toString('utf8');
const src = JSON.parse(raw);
const list = src.result.devices.list;

const lines = [];
const seen = new Set();
for (const e of list) {
  const model = (e.model || '').trim();
  const name = (e.name || '').trim();
  if (!model || !name || seen.has(model)) continue;
  seen.add(model);
  lines.push(model + '\t' + name);
}

fs.mkdirSync(path.dirname(OUT), { recursive: true });
const payload = lines.join('\n');
const gz = zlib.gzipSync(Buffer.from(payload, 'utf8'), { level: 9 });
fs.writeFileSync(OUT, gz);
console.log(`models=${lines.length} raw=${(payload.length / 1024).toFixed(0)}KB ` +
    `gz=${(gz.length / 1024).toFixed(0)}KB -> ${OUT}`);