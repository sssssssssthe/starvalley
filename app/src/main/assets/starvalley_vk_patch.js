/*
 * StarValley album patch - Vulkan capture-layer injection (Frida Gadget)
 *
 * v4: capture sizes differ per device (e.g. 1636x700 on one, 1520x716 on another),
 *     so payloads are generated at runtime by scaling a master RGBA image that the
 *     companion app stages to /data/local/tmp/svpatch/master.rgba (+ master.txt).
 *
 *     master.txt = "<width> <height> <mode>", mode = "blur" | "cover"
 *
 * Device discovery is portable (no hardcoded offsets):
 *   vkGetInstanceProcAddr(NULL,"vkCreateInstance") -> instance
 *   vkGetInstanceProcAddr(instance,"vkCreateDevice") -> VkDevice
 *   vkGetDeviceProcAddr(device,name) -> trampolines the game actually calls
 * Every VkDevice gets its own hooks (the game creates several).
 *
 * Pixels are replaced after the readback completes and before encoding.
 * Gadget stdout must stay clean -> all output goes to a log file.
 */
var LOG_PATH = "/sdcard/Android/data/com.miHoYo.Planet/files/svpatch-log.txt";
var logBuf = "";
function log(s) { try { logBuf += String(s) + "\n"; } catch (e) {} }
try { console.log = log; console.warn = log; console.error = log; } catch (e) {}
function flush() {
  try {
    var f = new File(LOG_PATH, "w");
    f.write("pid=" + Process.id + "\n" + logBuf);
    f.flush(); f.close();
  } catch (e) {}
}
try { setInterval(flush, 1000); } catch (e) {}

var REMOTE = "/data/local/tmp/svpatch/";
// legacy fixed payloads (fallback when master image is missing)
var FIXED = {
  "1639x703": REMOTE + "img_cache.rgba",
  "1636x700": REMOTE + "img_up.rgba",
  "256x108":  REMOTE + "img_tn.rgba",
};
var data = {};
Object.keys(FIXED).forEach(function (k) {
  try { data[k] = new Uint8Array(File.readAllBytes(FIXED[k])); log("[img] " + k + " " + data[k].length); }
  catch (e) { log("[img] " + k + " (absent)"); }
});

var master = null, masterW = 0, masterH = 0, mode = "blur";
try {
  var meta = new File(REMOTE + "master.txt", "r").readText().trim().split(/\s+/);
  masterW = parseInt(meta[0]) || 0;
  masterH = parseInt(meta[1]) || 0;
  mode = meta[2] || "blur";
  master = new Uint8Array(File.readAllBytes(REMOTE + "master.rgba"));
  log("[master] " + masterW + "x" + masterH + " mode=" + mode + " bytes=" + master.length);
} catch (e) { log("[!] master absent: " + e); }

var patchCache = {};

function buildPatch(W, H) {
  var key = W + "x" + H;
  if (patchCache[key]) return patchCache[key];
  if (!master || masterW < 2 || masterH < 2) return null;
  var out = new Uint8Array(W * H * 4);

  // small blurred master (for blurred side bars)
  var bw = 24, bh = Math.max(1, Math.round(24 * masterH / masterW));
  var blur = new Uint8Array(bw * bh * 4);
  for (var by = 0; by < bh; by++) {
    for (var bx = 0; bx < bw; bx++) {
      var sx0 = Math.floor(bx * masterW / bw), sx1 = Math.max(sx0 + 1, Math.floor((bx + 1) * masterW / bw));
      var sy0 = Math.floor(by * masterH / bh), sy1 = Math.max(sy0 + 1, Math.floor((by + 1) * masterH / bh));
      var r = 0, g = 0, b = 0, a = 0, n = 0;
      for (var sy = sy0; sy < sy1; sy += 2) {
        for (var sx = sx0; sx < sx1; sx += 2) {
          var ii = (sy * masterW + sx) * 4;
          r += master[ii]; g += master[ii + 1]; b += master[ii + 2]; a += master[ii + 3]; n++;
        }
      }
      if (!n) { r = g = b = 0; a = 255; n = 1; }
      var oo = (by * bw + bx) * 4;
      blur[oo] = (r / n) | 0; blur[oo + 1] = (g / n) | 0; blur[oo + 2] = (b / n) | 0; blur[oo + 3] = 255;
    }
  }

  var coverScale = Math.max(W / masterW, H / masterH);
  var covW = Math.round(masterW * coverScale), covH = Math.round(masterH * coverScale);
  var covX = Math.floor((W - covW) / 2), covY = Math.floor((H - covH) / 2);
  var fitScale = Math.min(W / masterW, H / masterH);
  var fitW = Math.round(masterW * fitScale), fitH = Math.round(masterH * fitScale);
  var fitX = Math.floor((W - fitW) / 2), fitY = Math.floor((H - fitH) / 2);

  for (var y = 0; y < H; y++) {
    var row = (H - 1 - y) * W * 4;   // readback memory is vertically flipped
    for (var x = 0; x < W; x++) {
      var o = row + x * 4;
      var sxp, syp;
      if (mode === "cover") {
        sxp = Math.floor((x - covX) / coverScale);
        syp = Math.floor((y - covY) / coverScale);
      } else if (x >= fitX && x < fitX + fitW && y >= fitY && y < fitY + fitH) {
        sxp = Math.floor((x - fitX) / fitScale);
        syp = Math.floor((y - fitY) / fitScale);
      } else {
        var bx2 = Math.floor(x * bw / W), by2 = Math.floor(y * bh / H);
        var k = (by2 * bw + bx2) * 4;
        out[o] = blur[k]; out[o + 1] = blur[k + 1]; out[o + 2] = blur[k + 2]; out[o + 3] = 255;
        continue;
      }
      if (sxp < 0) sxp = 0; else if (sxp >= masterW) sxp = masterW - 1;
      if (syp < 0) syp = 0; else if (syp >= masterH) syp = masterH - 1;
      var i = (syp * masterW + sxp) * 4;
      out[o] = master[i]; out[o + 1] = master[i + 1]; out[o + 2] = master[i + 2]; out[o + 3] = 255;
    }
  }
  patchCache[key] = out;
  log("[build] " + key + " mode=" + mode);
  return out;
}

var vk = null, gipa = null, gdpa = null;
var device = null;
var devList = [];
var bufMem = {};
var memBase = {};
var pending = [];
var attachedPtrs = {};

function utf8(s) { return Memory.allocUtf8String(s); }

function resolve(name) {
  var p = null;
  try { if (gdpa && device) p = gdpa(device, utf8(name)); } catch (e) {}
  if (!p || p.isNull()) { try { p = gipa(ptr(0), utf8(name)); } catch (e) {} }
  return p;
}

function ensureBase(mem) {
  if (memBase[mem]) return memBase[mem];
  for (var i = 0; i < devList.length; i++) {
    var d = devList[i];
    if (!d.pfnMap) continue;
    var out = Memory.alloc(8);
    var res = -1;
    try { res = d.pfnMap(d.device, ptr(mem), uint64(0), uint64("0xffffffffffffffff"), 0, out); } catch (e) { continue; }
    if (res === 0) {
      memBase[mem] = out.readPointer();
      log("[map] " + mem + " -> " + memBase[mem]);
      return memBase[mem];
    }
  }
  return null;
}

function patchAll(reason) {
  if (!pending.length) return;
  var list = pending; pending = [];
  for (var i = 0; i < list.length; i++) {
    var it = list[i];
    try {
      var img = buildPatch(it.w, it.h) || data[it.w + "x" + it.h];
      if (!img) { log("[!] no payload for " + it.w + "x" + it.h); continue; }
      var base = ensureBase(it.mem);
      if (!base) { log("[!] no host map for mem " + it.mem); continue; }
      base.add(it.off).writeByteArray(img);
      log("[patch] " + it.w + "x" + it.h + " (" + reason + ")");
    } catch (e) { log("[!] patch " + e); }
  }
}

function hook(name, spec) {
  try {
    var p = resolve(name);
    if (!p || p.isNull()) { log("[!] unresolved " + name); return; }
    var key = name + "@" + p.toString();
    if (attachedPtrs[key]) return;
    attachedPtrs[key] = true;
    Interceptor.attach(p, spec);
    log("[+] hook " + name + " @" + p);
  } catch (e) { log("[!] hook " + name + " : " + e); }
}

function install() {
  try {
    var mp = resolve("vkMapMemory");
    if (mp && !mp.isNull()) {
      var pfnMap = new NativeFunction(mp, "int", ["pointer","pointer","uint64","uint64","uint32","pointer"]);
      devList.push({ device: device, pfnMap: pfnMap });
    }
    var copies = 0;
    hook("vkBindBufferMemory", { onEnter: function (a) {
      try { bufMem[a[1].toString()] = { mem: a[2].toString(), off: parseInt(a[3].toString()) }; } catch (e) {}
    }});
    hook("vkDestroyBuffer", { onEnter: function (a) {
      try { delete bufMem[a[1].toString()]; } catch (e) {}
    }});
    hook("vkCmdCopyImageToBuffer", { onEnter: function (a) {
      try {
        var n = a[4].toInt32(), r = a[5];
        if (n <= 0 || r.isNull()) return;
        var w = r.add(44).readU32(), h = r.add(48).readU32();
        copies++;
        var info = bufMem[a[3].toString()];
        log("[copy] #" + copies + " " + w + "x" + h + (info ? "" : " (no bind)"));
        if (!info) return;
        // build the scaled payload now, so the post-fence patch is instant
        if (!patchCache[w + "x" + h]) { try { buildPatch(w, h); } catch (e) { log("[!] build " + e); } }
        pending.push({ mem: info.mem, off: info.off + parseInt(r.readU64().toString()), w: w, h: h });
      } catch (e) {}
    }});
    ["vkWaitForFences", "vkQueueWaitIdle", "vkDeviceWaitIdle"].forEach(function (nm) {
      hook(nm, { onLeave: function (r) {
        try { if (r.toInt32() === 0) patchAll(nm); } catch (e) {}
      }});
    });
    hook("vkGetFenceStatus", { onLeave: function (r) {
      try { if (r.toInt32() === 0) setTimeout(function () { patchAll("poll"); }, 30); } catch (e) {}
    }});
    log("[*] device hooks ready device=" + device + " devices=" + devList.length);
  } catch (e) { log("[!] install " + e); }
}

function onDevice(d) {
  try {
    device = d;
    log("[device] " + d);
    setTimeout(function () { install(); }, 0);
  } catch (e) { log("[!] onDevice " + e); }
}

function onInstance(inst) {
  try {
    var cd = gipa(inst, utf8("vkCreateDevice"));
    if (!cd || cd.isNull()) { log("[!] vkCreateDevice null"); return; }
    var key = "vkCreateDevice@" + cd.toString();
    if (attachedPtrs[key]) return;
    attachedPtrs[key] = true;
    Interceptor.attach(cd, {
      onEnter: function (a) { try { this.pOut = a[3]; } catch (e) {} },
      onLeave: function (r) {
        try {
          if (r.toInt32() !== 0 || !this.pOut || this.pOut.isNull()) return;
          var d = this.pOut.readPointer();
          if (d && !d.isNull()) onDevice(d);
        } catch (e) { log("[!] createDevice " + e); }
      }
    });
    log("[+] hook vkCreateDevice @" + cd);
  } catch (e) { log("[!] onInstance " + e); }
}

function boot() {
  try {
    vk = Process.findModuleByName("libvulkan.so");
    if (!vk) return false;
    gipa = new NativeFunction(vk.getExportByName("vkGetInstanceProcAddr"), "pointer", ["pointer", "pointer"]);
    gdpa = new NativeFunction(vk.getExportByName("vkGetDeviceProcAddr"), "pointer", ["pointer", "pointer"]);
    log("[vk] " + vk.base);
    var spec = {
      onEnter: function (a) { try { this.pInst = a[2]; } catch (e) {} },
      onLeave: function (r) {
        try {
          if (r.toInt32() !== 0 || !this.pInst || this.pInst.isNull()) return;
          var inst = this.pInst.readPointer();
          if (inst && !inst.isNull()) setTimeout(function () { onInstance(inst); }, 0);
        } catch (e) { log("[!] createInstance " + e); }
      }
    };
    var p1 = gipa(ptr(0), utf8("vkCreateInstance"));
    if (p1 && !p1.isNull()) { Interceptor.attach(p1, spec); log("[+] hook vkCreateInstance @ " + p1); }
    try {
      var p2 = vk.getExportByName("vkCreateInstance");
      if (p2 && !p2.isNull() && (!p1 || !p1.equals(p2))) { Interceptor.attach(p2, spec); log("[+] hook vkCreateInstance(export) @ " + p2); }
    } catch (e) {}
    return true;
  } catch (e) { log("[!] boot " + e); return false; }
}

var ticks = 0;
var timer = setInterval(function () {
  try {
    ticks++;
    if (ticks > 180000) { clearInterval(timer); return; }
    if (boot()) { clearInterval(timer); log("[*] boot done"); }
  } catch (e) {}
}, 1);
log("[*] script started");
