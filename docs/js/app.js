/* App Store web — all app data, descriptions and icons load live from Google Drive. */
(function () {
  'use strict';

  var API_KEY = 'AIzaSyAX7T6Vd75LnhQg15IydOLEYqjfGUT8TO8';
  var ROOT_FOLDER = '1PBrhSIvDk0QrgNS6XeTeA1RDLFPeTqKV';
  var API = 'https://www.googleapis.com/drive/v3/files';

  var state = { apps: [], platform: 'Android', query: '' };

  function $(id) { return document.getElementById(id); }

  function toast(msg) {
    var t = $('toast');
    t.textContent = msg;
    t.hidden = false;
    clearTimeout(t._h);
    t._h = setTimeout(function () { t.hidden = true; }, 2600);
  }

  function esc(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;')
      .replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }

  function fmtSize(bytes) {
    if (!bytes || bytes <= 0) return '';
    var mb = bytes / (1024 * 1024);
    if (mb >= 1000) return (mb / 1024).toFixed(2) + ' GB';
    return (mb >= 10 ? Math.round(mb * 10) / 10 : Math.round(mb * 100) / 100) + ' MB';
  }

  function driveGet(params) {
    var qs = Object.keys(params).map(function (k) {
      return encodeURIComponent(k) + '=' + encodeURIComponent(params[k]);
    }).join('&');
    function once(n) {
      return fetch(API + '?' + qs).then(function (r) {
        if (r.ok) return r.json();
        // Force load: retry once on temporary Drive errors (429/5xx).
        if (n > 0 && (r.status === 429 || r.status >= 500)) {
          return new Promise(function (res) { setTimeout(res, 800); }).then(function () { return once(n - 1); });
        }
        throw new Error('Drive error ' + r.status);
      });
    }
    return once(1);
  }

  // Drive icon files: the alt=media URL is sent as an attachment, so the
  // browser blocks it as an image. The thumbnail URL returns a real image.
  function thumbUrl(fileId, size) {
    return 'https://drive.google.com/thumbnail?id=' + encodeURIComponent(fileId) + '&sz=w' + (size || 256);
  }

  function listAll(query) {
    var out = [];
    function page(token) {
      var p = {
        q: query,
        key: API_KEY,
        fields: 'files(id,name,mimeType,size,modifiedTime,thumbnailLink,iconLink),nextPageToken',
        pageSize: 1000
      };
      if (token) p.pageToken = token;
      return driveGet(p).then(function (d) {
        out = out.concat(d.files || []);
        if (d.nextPageToken) return page(d.nextPageToken);
        return out;
      });
    }
    return page(null);
  }

  function findSubfolder(parentId, name) {
    return driveGet({
      q: "'" + parentId + "' in parents and mimeType = 'application/vnd.google-apps.folder' and name = '" + name + "' and trashed = false",
      key: API_KEY,
      fields: 'files(id)'
    }).then(function (d) {
      return (d.files && d.files[0]) ? d.files[0].id : null;
    });
  }

  function stripExt(name, exts) {
    for (var i = 0; i < exts.length; i++) {
      if (name.toLowerCase().endsWith(exts[i])) return name.slice(0, -exts[i].length);
    }
    return name;
  }

  function parseFile(f, apiKey, iconMap, mdMap, platform) {
    var stripped = stripExt(f.name, ['.apk', '.APK', '.zip', '.ZIP']);
    var isWin = platform === 'Windows';
    var verName = '1.0', verCode = 1, patchName = '', patchVersion = '';
    var before = null, name = '', pkg = '';

    // Standard APK name:
    // AppName_package.name_vX.Y.Z_build_N[_patchesName_patches_vP.Q.R]
    //   app name        = start to first "_"
    //   package name    = after first "_" to "_v"
    //   version         = after "_v" to "_build"
    //   build number    = after "_build_"
    //   patches name    = between build "_" and "_patches"
    //   patches version = after "_patches_v" to end
    var ab = isWin ? null : stripped.match(/_(?:build|buid)_(\d+)(?:_(.*))?$/i);
    if (ab) {
      var head = stripped.slice(0, ab.index);
      var vi = head.lastIndexOf('_v');
      if (vi !== -1 && head.slice(0, vi).indexOf('.') !== -1) {
        var appPkg = head.slice(0, vi);
        verName = head.slice(vi + 2);
        verCode = parseInt(ab[1], 10) || verCode;
        var tail = ab[2] || '';
        var pm = tail.match(/_(?:patches|patch)_v([\d.]+)$/i);
        if (pm) {
          patchVersion = pm[1];
          patchName = tail.slice(0, pm.index).split('_').filter(function (t) {
            return t && !/^(patches|patch)$/i.test(t);
          }).join(' ').trim();
        }
        var us = appPkg.indexOf('_');
        name = (us === -1 ? appPkg : appPkg.slice(0, us)).trim();
        pkg = us === -1 ? '' : appPkg.slice(us + 1).trim();
        before = appPkg;
      }
    }

    if (before === null) {
      // Generic parsing for Windows ZIPs and other names
      var vm = null, m, re = /_v([^_]+)/g;
      while ((m = re.exec(stripped)) !== null) {
        if (stripped.slice(0, m.index).indexOf('.') !== -1) { vm = m[1]; break; }
      }
      // Windows ZIPs have no package prefix: accept a plain _vN.N segment
      var wvm = null;
      if (isWin && !vm) {
        var wm = stripped.match(/_v(\d[\d.]*)/);
        if (wm) wvm = wm[1];
      }
      if (wvm) vm = wvm;
      if (vm) {
        verName = vm;
        var code = parseInt(vm.replace(/\./g, ''), 10);
        if (!isNaN(code)) verCode = code;
      }
      var bm = stripped.match(/_(?:build|buid)_(\d+)/i);
      if (bm) verCode = parseInt(bm[1], 10) || verCode;

      if (wvm) before = stripped.slice(0, stripped.indexOf('_v' + wvm)).replace(/_+$/, '');
      else before = vm ? stripped.slice(0, stripped.indexOf('_v' + vm)).replace(/_+$/, '') : stripped;
      var segs = before.split('_'), pkgIdx = -1;
      for (var i = segs.length - 1; i >= 0; i--) {
        if (segs[i].indexOf('.') !== -1 && segs[i].indexOf(' ') === -1) { pkgIdx = i; break; }
      }
      pkg = pkgIdx >= 0 ? segs.slice(pkgIdx).join('_') : '';
      name = pkgIdx > 0 ? segs.slice(0, pkgIdx).join(' ').trim() : before.replace(/_/g, ' ').trim();
    }
    if (!pkg) {
      pkg = 'com.drive.app.' + before.split('_').join('').toLowerCase().replace(/\+/g, 'plus').replace(/ /g, '');
    }

    var key = before;
    if (!(mdMap[key] || iconMap[key])) {
      var cand = Object.keys(mdMap).concat(Object.keys(iconMap)).find(function (k) {
        return before.indexOf(k) === 0 && before.length > k.length && !/[A-Za-z0-9]/.test(before[k.length]);
      });
      if (cand) key = cand;
    }

    var icon = iconMap[key] || iconMap[stripExt(f.name, ['.apk', '.zip'])] ||
      f.thumbnailLink || f.iconLink || '';
    var mdId = mdMap[key] || mdMap[stripExt(f.name, ['.apk', '.zip'])] || null;

    return {
      id: f.id, packageName: pkg, name: name || f.name,
      versionName: verName, versionCode: verCode,
      patchName: patchName, patchVersion: patchVersion,
      size: parseInt(f.size || '0', 10) || 0,
      fileName: f.name, mdId: mdId, iconUrl: icon,
      inlineDesc: '', platform: platform || 'Android',
      downloadUrl: 'https://drive.google.com/uc?export=download&id=' + f.id
    };
  }

  function parseFolder(folderId, platform) {
    return listAll("'" + folderId + "' in parents and trashed = false").then(function (files) {
      var isWin = platform === 'Windows';
      var apps = files.filter(function (f) {
        return isWin
          ? (f.mimeType === 'application/zip' || /\.zip$/i.test(f.name))
          : (f.mimeType === 'application/vnd.android.package-archive' || /\.apk$/i.test(f.name));
      });
      var iconMap = {}, mdMap = {};
      files.forEach(function (f) {
        if ((f.mimeType || '').indexOf('image/') === 0) {
          iconMap[f.name.replace(/\.(png|PNG|jpg|jpeg|webp)$/, '').trim()] = thumbUrl(f.id, 256);
        } else if (/\.md$/i.test(f.name)) {
          mdMap[f.name.replace(/\.md$/i, '').trim()] = f.id;
        }
      });
      return {
        apps: apps.map(function (f) { return parseFile(f, API_KEY, iconMap, mdMap, platform); }),
        icons: iconMap, mds: mdMap
      };
    });
  }

  function siblingKey(n) {
    var k = String(n || '').trim();
    if (/\.md$/i.test(k)) k = k.slice(0, -3);
    var m = k.match(/\.(png|PNG|jpg|jpeg|webp)$/);
    if (m) k = k.slice(0, -m[0].length);
    return k.trim();
  }

  function parseManifestSize(v) {
    if (v == null) return 0;
    if (typeof v === 'number') return Math.floor(v);
    var m = String(v).trim().match(/^([\d.]+)\s*([KMGT]?B)?$/i);
    if (!m) return 0;
    var mult = { GB: 1073741824, MB: 1048576, KB: 1024 }[(m[2] || '').toUpperCase()] || 1;
    return Math.floor(parseFloat(m[1]) * mult);
  }

  function parseManifestEntry(o, iconMap, mdMap) {
    if (!o) return null;
    var pkg = String(o.packageName || '').trim() ||
      ('com.manifest.' + String(o.name || 'app').toLowerCase().replace(/[^a-z0-9]+/g, '.').replace(/^\.+|\.+$/g, '') || 'com.manifest.app');
    var name = String(o.name || '').trim() || pkg;
    var icon = o.iconUrl || '';
    if (!icon && o.iconFileName) {
      var fileId = iconMap[siblingKey(o.iconFileName)];
      if (fileId) icon = thumbUrl(fileId, 256);
    }
    var mdId = o.mdFileName ? (mdMap[siblingKey(o.mdFileName)] || null) : null;
    return {
      id: 'manifest_' + pkg,
      packageName: pkg, name: name,
      versionName: String(o.versionName || '').trim() || '1.0', versionCode: o.versionCode || 1,
      size: parseManifestSize(o.size), fileName: o.fileName || '', mdId: mdId,
      iconUrl: icon, downloadUrl: o.downloadUrl || '',
      inlineDesc: mdId ? '' : (o.description || ''),
      platform: 'Windows'
    };
  }

  function fetchManifest(folderId) {
    return driveGet({
      q: "'" + folderId + "' in parents and name = 'store_manifest.json' and trashed = false",
      key: API_KEY, fields: 'files(id)'
    }).then(function (d) {
      if (!d.files || !d.files[0]) return [];
      return fetch(API + '/' + d.files[0].id + '?alt=media&key=' + API_KEY).then(function (r) {
        if (!r.ok) throw new Error('store_manifest.json download failed (HTTP ' + r.status + ')');
        return r.json().then(function (j) {
          if (!Array.isArray(j)) throw new Error('store_manifest.json must contain a [...] array');
          return j;
        }).catch(function (e) {
          throw new Error('store_manifest.json invalid: ' + (e.message || 'bad JSON'));
        });
      });
    });
  }

  function fetchManifestSafe(folderId) {
    return fetchManifest(folderId).catch(function (e) {
      toast(e.message);
      return [];
    });
  }

  function dedupe(list) {
    var byPkg = {};
    list.forEach(function (a) {
      if (!byPkg[a.packageName] || a.id.length > byPkg[a.packageName].id.length) byPkg[a.packageName] = a;
    });
    return Object.keys(byPkg).map(function (k) { return byPkg[k]; });
  }

  function listFolderMaps(folderId) {
    return listAll("'" + folderId + "' in parents and trashed = false").then(function (files) {
      var icons = {}, mds = {};
      files.forEach(function (f) {
        if ((f.mimeType || '').indexOf('image/') === 0) {
          icons[f.name.replace(/\.(png|PNG|jpg|jpeg|webp)$/, '').trim()] = f.id;
        } else if (/\.md$/i.test(f.name)) {
          mds[f.name.replace(/\.md$/i, '').trim()] = f.id;
        }
      });
      return { icons: icons, mds: mds };
    }).catch(function () { return { icons: {}, mds: {} }; });
  }

  function loadApps() {
    var stats = $('statsLine'), list = $('appList'), empty = $('emptyState');
    stats.textContent = 'Loading apps...';
    list.innerHTML = '';
    empty.hidden = true;
    $('pullHint').hidden = false;

    var otherPlatform = state.platform === 'Android' ? 'Windows' : 'Android';
    findSubfolder(ROOT_FOLDER, state.platform).then(function (subId) {
      return findSubfolder(ROOT_FOLDER, otherPlatform).then(function (otherSubId) {
        return findSubfolder(ROOT_FOLDER, 'Web').then(function (webId) {
          var jobs = [parseFolder(ROOT_FOLDER, state.platform)];
          if (subId) jobs.push(parseFolder(subId, state.platform));
          jobs.push(otherSubId ? parseFolder(otherSubId, otherPlatform) : Promise.resolve(null));
          jobs.push(webId ? listFolderMaps(webId) : Promise.resolve(null));
          jobs.push(webId ? fetchManifestSafe(webId) : Promise.resolve([]));
          return Promise.all(jobs);
        });
      });
    }).then(function (parts) {
      var manifest = parts[parts.length - 1] || [];
      var appFolders = parts.slice(0, parts.length - 3);
      var otherMaps = parts[parts.length - 3];
      var webMaps = parts[parts.length - 2];
      var iconMap = {}, mdMap = {}, all = [];
      function mergeMaps(f) {
        if (!f) return;
        Object.keys(f.icons).forEach(function (k) { if (!iconMap[k]) iconMap[k] = f.icons[k]; });
        Object.keys(f.mds).forEach(function (k) { if (!mdMap[k]) mdMap[k] = f.mds[k]; });
      }
      mergeMaps(webMaps);
      appFolders.forEach(function (f) { if (f) all = all.concat(f.apps); mergeMaps(f); });
      mergeMaps(otherMaps);
      manifest.forEach(function (m) {
        var app = parseManifestEntry(m, iconMap, mdMap);
        if (!app || app.platform !== state.platform) return;
        var idx = -1;
        for (var i = 0; i < all.length; i++) {
          if (all[i].packageName === app.packageName) { idx = i; break; }
        }
        if (idx >= 0) all[idx] = app; else all.push(app);
      });
      all = dedupe(all);
      all.sort(function (a, b) { return a.name.localeCompare(b.name); });
      state.apps = all;
      state.storeApp = all.find(function (a) { return a.packageName === 'com.mahmuduls.appstore'; }) || null;
      var vf = $('versionFooter');
      if (vf) vf.textContent = state.storeApp ? 'Version ' + state.storeApp.versionName : '';
      render();
    }).catch(function (e) {
      stats.textContent = 'Failed to load apps. Check connection and retry.';
      toast('Load failed: ' + e.message);
    }).finally(function () {
      $('pullHint').hidden = true;
    });
  }

  function patchLabel(a) {
    if (a.patchName && a.patchVersion) return ' \u2022 ' + a.patchName + ' v' + a.patchVersion;
    if (a.patchVersion) return ' \u2022 v' + a.patchVersion;
    if (a.patchName) return ' \u2022 ' + a.patchName;
    return '';
  }

  function render() {
    var q = state.query.trim().toLowerCase();
    var list = state.apps.filter(function (a) {
      return !q || a.name.toLowerCase().indexOf(q) !== -1 || a.packageName.toLowerCase().indexOf(q) !== -1;
    });
    $('statsLine').textContent = state.apps.length + ' apps • updated live from Google Drive';
    $('emptyState').hidden = list.length !== 0;
    $('appList').innerHTML = list.map(function (a, i) {
      return '<div class="app-card" data-i="' + i + '">' +
        (a.iconUrl ? '<img class="app-icon" loading="lazy" src="' + esc(a.iconUrl) + '" data-url="' + esc(a.iconUrl) + '" alt="">' :
          '<div class="app-icon" style="display:flex;align-items:center;justify-content:center;font-weight:700;font-size:22px;color:var(--primary)">' + esc(a.name.charAt(0).toUpperCase()) + '</div>') +
        '<div class="app-info"><div class="app-name">' + esc(a.name) + '</div>' +
        (a.platform === 'Windows' ? '' : '<div class="app-pkg">' + esc(a.packageName) + '</div>') +
        '<div class="app-ver">v' + esc(a.versionName) + esc(patchLabel(a)) + (a.size ? ' • ' + esc(fmtSize(a.size)) : '') + '</div></div>' +
        '<a class="btn-download" href="' + esc(a.downloadUrl) + '" data-dl="' + i + '">Download</a>' +
        '</div>';
    }).join('');
    // stash filtered list for modal lookup
    render._list = list;
  }

  function fetchMd(mdId) {
    var urls = [
      API + '/' + mdId + '?alt=media&key=' + API_KEY,
      'https://content.googleapis.com/drive/v3/files/' + mdId + '?alt=media&key=' + API_KEY
    ];
    function get(u) {
      return fetch(u).then(function (r) {
        if (!r.ok) throw new Error('md ' + r.status);
        return r.text();
      });
    }
    // Force load: if Drive blocks the download (CORS / 429), read the same
    // file through a text proxy that allows browser requests.
    function viaProxy() {
      return fetch('https://r.jina.ai/' + API + '/' + mdId + '?alt=media&key=' + API_KEY, {
        headers: { 'X-Return-Format': 'html' }
      }).then(function (r) {
        if (!r.ok) throw new Error('md ' + r.status);
        return r.text();
      }).then(function (html) {
        // The proxy returns the raw file inside a <pre> block, so line breaks stay.
        var doc = new DOMParser().parseFromString(html, 'text/html');
        var pre = doc.querySelector('pre');
        return pre ? pre.textContent : html;
      });
    }
    return get(urls[0]).catch(function () { return get(urls[1]); }).catch(viaProxy);
  }

  function inlineMd(s) {
    // escape, unescape md, bold, markdown links, then bare URLs
    s = s.replace(/\\_/g, '_');
    s = esc(s);
    s = s.replace(/\*\*(.+?)\*\*/g, '<strong>$1</strong>');
    // [text](url) -> <a>text</a>. Held as placeholders so the bare-URL pass
    // below cannot wrap the href or the link text a second time.
    var mdLinks = [];
    s = s.replace(/\[([^\[\]]+)\]\((https?:\/\/[^\s)]+)\)/g, function (m, text, url) {
      mdLinks.push('<a href="' + url + '" target="_blank" rel="noopener">' + text + '</a>');
      return '\u0000L' + (mdLinks.length - 1) + '\u0000';
    });
    s = s.replace(/(https?:\/\/[\w\d\-._~:/?#\[\]@!$&'()*+,;=%]+)/g, '<a href="$1" target="_blank" rel="noopener">$1</a>');
    s = s.replace(/\u0000L(\d+)\u0000/g, function (m, i) { return mdLinks[+i]; });
    return s;
  }

  function renderMd(text) {
    var html = '', para = [];
    function flushPara() {
      if (para.length) { html += '<p>' + para.join('<br>') + '</p>'; para = []; }
    }
    text.split('\n').forEach(function (rawLine) {
      var raw = rawLine.replace(/^\s+/, '');
      if (!raw.trim()) return;
      var h = raw.indexOf('### ') === 0 ? 3 : raw.indexOf('## ') === 0 ? 2 : raw.indexOf('# ') === 0 ? 1 : 0;
      var isNum = /^\d+\.\s/.test(raw);
      var isBul = raw.indexOf('* ') === 0 || raw.indexOf('- ') === 0;
      if (h > 0) {
        flushPara();
        html += '<div class="md-h' + h + '">' + inlineMd(raw.replace(/^#{1,3}\s+/, '')) + '</div>';
      } else if (isBul || isNum) {
        flushPara();
        var body = isNum ? raw.replace(/^\d+\.\s/, '') : raw.slice(2);
        var prefix = isNum ? raw.match(/^\d+/)[0] + '. ' : '• ';
        html += '<div class="md-li">' + esc(prefix) + inlineMd(body) + '</div>';
      } else {
        para.push(inlineMd(raw.trim()));
      }
    });
    flushPara();
    return html || '<p>No description.</p>';
  }

  function sectionAfter(text, keyword) {
    var lines = text.split('\n');
    for (var i = 0; i < lines.length; i++) {
      var t = lines[i].trim();
      if (t.indexOf('## ') === 0 && t.toLowerCase().indexOf(keyword) !== -1) {
        // stop at the next heading so a later section's URL is never picked
        var out = [];
        for (var j = i + 1; j < lines.length; j++) {
          if (/^#{1,3}\s/.test(lines[j].trim())) break;
          out.push(lines[j]);
        }
        return out.join('\n').trim();
      }
    }
    return '';
  }

  function firstUrl(text) {
    // Prefer the target of a markdown link: [text](url) — the raw URL scan
    // below would otherwise carry the closing ")" into the URL.
    var md = text.match(/\]\((https?:\/\/[^\s)]+)\)/);
    if (md) return md[1];
    var m = text.match(/https?:\/\/[\w\d\-._~:/?#\[\]@!$&'()*+,;=%]+/);
    return m ? m[0].replace(/[.,;:)]+$/, '') : null;
  }

  function openModal(app) {
    $('mIcon').src = app.iconUrl || 'icons/icon.png';
    $('mDownload').style.display = '';
    $('mDownload').textContent = 'Download';
    $('mDownload').href = app.downloadUrl;
    $('mName').textContent = app.name;
    $('mPkg').textContent = app.platform === 'Windows' ? '' : app.packageName;
    $('mPkg').style.display = app.platform === 'Windows' ? 'none' : '';
    $('mVer').textContent = 'v' + app.versionName + patchLabel(app) + (app.size ? ' • ' + fmtSize(app.size) : '');
    $('modalClose').style.display = '';
    $('mDesc').innerHTML = 'Loading description...';
    $('mDesc').scrollTop = 0;
    $('mActions').innerHTML = '';
    $('modal').hidden = false;
    document.body.style.overflow = 'hidden';
    function finishDesc(text) {
      var clean = (text || '').trim();
      $('mDesc').innerHTML = clean ? renderMd(clean) : '<p>No description.</p>';
      // Copy Settings / Open Link / Share App buttons, same as the app dialog
      var btns = '';
      var settings = sectionAfter(clean, 'settings');
      if (settings) btns += '<button class="btn-outline" data-act="copy">Copy Settings</button>';
      var linkUrl = firstUrl(sectionAfter(clean, 'link'));
      if (linkUrl) btns += '<a class="btn-outline" href="' + esc(linkUrl) + '" target="_blank" rel="noopener">Open Link</a>';
      $('mActions').innerHTML = btns;
      $('mActions').querySelectorAll('button').forEach(function (b) {
        b.addEventListener('click', function () {
          var t = settings.replace(/\\_/g, '_');
          if (navigator.clipboard) navigator.clipboard.writeText(t).then(function () { toast('Settings copied'); });
        });
      });
      $('mActions')._app = app;
      $('mActions')._settings = settings;
    }
    if (app.mdId) {
      fetchMd(app.mdId).then(finishDesc).catch(function () { finishDesc(''); });
    } else if (app.inlineDesc) {
      finishDesc(app.inlineDesc);
    } else {
      finishDesc('Discovered APK from Google Drive: ' + app.fileName + '.');
    }
  }

  function closeModal() {
    $('modal').hidden = true;
    document.body.style.overflow = '';
  }

  function findFileByName(folderId, name) {
    return driveGet({
      q: "'" + folderId + "' in parents and name = '" + name + "' and trashed = false",
      key: API_KEY,
      fields: 'files(id,name)'
    }).then(function (d) {
      return (d.files && d.files[0]) || null;
    });
  }

  function findFileByPrefix(folderId, prefix, suffix) {
    return listAll("'" + folderId + "' in parents and trashed = false").then(function (files) {
      return files.find(function (f) {
        return f.name.indexOf(prefix) === 0 && (!suffix || f.name.toLowerCase().endsWith(suffix));
      }) || null;
    });
  }

  function parseContactMd(text) {
    var entries = [];
    // A text proxy can join the "* Label: value" lines into one line.
    text = text.replace(/\s+\*\s+(?=[A-Za-z][A-Za-z ]*:)/g, '\n* ');
    text.split('\n').forEach(function (raw) {
      var line = raw.trim().replace(/^[-*]\s+/, '');
      var i = line.indexOf(':');
      if (i > 0) {
        var label = line.slice(0, i).trim(), value = line.slice(i + 1).trim();
        if (label && value) entries.push({ label: label, value: value });
      }
    });
    return entries;
  }

  function contactHref(label, value) {
    var l = label.toLowerCase(), v = (value || '').trim();
    var digits = v.replace(/[^0-9+]/g, '');
    if (/mobile|phone|call/.test(l)) return 'tel:' + v;
    if (l.indexOf('whatsapp') !== -1) return 'https://wa.me/' + (digits || v);
    if (l.indexOf('messenger') !== -1) return 'https://m.me/' + v;
    if (l.indexOf('instagram') !== -1) return 'https://instagram.com/' + v;
    if (l.indexOf('facebook') !== -1) return 'https://facebook.com/' + v;
    if (l.indexOf('telegram') !== -1) return 'https://t.me/' + v;
    if (l.indexOf('email') !== -1 || l.indexOf('mail') !== -1) return 'mailto:' + v;
    if (l.indexOf('twitter') !== -1 || /^\s*x\s*$/.test(l)) return 'https://x.com/' + v;
    if (l.indexOf('github') !== -1) return 'https://github.com/' + v;
    if (l.indexOf('website') !== -1 || l.indexOf('web') !== -1) return /^https?:\/\//i.test(v) ? v : 'https://' + v;
    if (l.indexOf('location') !== -1 || l.indexOf('address') !== -1) return 'https://maps.google.com/?q=' + encodeURIComponent(v);
    return v;
  }

  function linkifyContact(value) {
    var v = value;
    if (/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(v)) return '<a href="mailto:' + esc(v) + '">' + esc(v) + '</a>';
    if (/^https?:\/\//i.test(v)) return '<a href="' + esc(v) + '" target="_blank" rel="noopener">' + esc(v) + '</a>';
    if (/^\+?[0-9][0-9\s\-()]{5,}$/.test(v)) {
      var num = v.replace(/[^0-9+]/g, '');
      return '<a href="https://wa.me/' + esc(num) + '" target="_blank" rel="noopener">' + esc(v) + '</a>';
    }
    return esc(v);
  }

  // Same icon set/colours as the Android Contact dialog.
  function contactIcon(label) {
    var l = label.toLowerCase();
    var svg = function (d, color) {
      return '<svg viewBox="0 0 24 24" width="18" height="18" fill="' + color + '" aria-hidden="true">' + d + '</svg>';
    };
    if (l.indexOf('whatsapp') !== -1) return svg('<path d="M12.04 2C6.58 2 2.13 6.45 2.13 11.91c0 1.75.46 3.45 1.32 4.95L2 22l5.25-1.38a9.9 9.9 0 0 0 4.79 1.22c5.46 0 9.91-4.45 9.91-9.91S17.5 2 12.04 2zm5.8 14.09c-.24.68-1.42 1.3-1.95 1.35-.53.05-1.03.24-3.48-.72-2.95-1.16-4.81-4.2-4.96-4.4-.14-.19-1.17-1.56-1.17-2.98s.74-2.12 1.01-2.41c.26-.29.58-.36.77-.36.19 0 .39 0 .56.01.18.01.42-.07.66.5.24.58.82 2 .89 2.14.07.14.12.31.03.5-.09.19-.14.31-.29.48-.14.17-.3.38-.43.51-.14.14-.29.29-.12.58.17.29.75 1.24 1.61 2.01 1.11.99 2.04 1.3 2.33 1.44.29.14.46.12.63-.07.17-.19.72-.84.91-1.13.19-.29.39-.24.65-.14.26.1 1.68.79 1.97.94.29.14.48.22.55.34.07.12.07.72-.17 1.4z"/>', '#25D366');
    if (l.indexOf('messenger') !== -1) return svg('<path d="M12 2C6.36 2 2 6.13 2 11.7c0 2.91 1.19 5.44 3.14 7.17.16.14.26.35.27.57l.05 1.78c.02.57.6.94 1.12.71l1.99-.88c.17-.07.36-.09.54-.04 1.03.28 2.12.43 3.25.43 5.64 0 10-4.13 10-9.7C22 6.13 17.64 2 12 2zm6 7.46-2.94 4.66c-.47.74-1.47.93-2.18.41l-2.34-1.75a.6.6 0 0 0-.72 0l-3.16 2.4c-.42.32-.97-.18-.69-.63l2.94-4.66c.47-.74 1.47-.93 2.18-.41l2.34 1.75a.6.6 0 0 0 .72 0l3.16-2.4c.42-.32.97.18.69.63z"/>', '#0084FF');
    if (l.indexOf('instagram') !== -1) return svg('<path d="M7 2h10a5 5 0 0 1 5 5v10a5 5 0 0 1-5 5H7a5 5 0 0 1-5-5V7a5 5 0 0 1 5-5zm0 2a3 3 0 0 0-3 3v10a3 3 0 0 0 3 3h10a3 3 0 0 0 3-3V7a3 3 0 0 0-3-3H7zm5 3.5a4.5 4.5 0 1 1 0 9 4.5 4.5 0 0 1 0-9zm0 2a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5zm5.25-3.25a1 1 0 1 1 0 2 1 1 0 0 1 0-2z"/>', '#E4405F');
    if (l.indexOf('github') !== -1) return svg('<path d="M12 .5C5.65.5.5 5.65.5 12a11.5 11.5 0 0 0 7.86 10.92c.58.1.79-.25.79-.55v-1.93c-3.2.7-3.88-1.54-3.88-1.54-.52-1.33-1.28-1.68-1.28-1.68-1.05-.72.08-.7.08-.7 1.16.08 1.77 1.19 1.77 1.19 1.03 1.77 2.7 1.26 3.36.96.1-.75.4-1.26.73-1.55-2.55-.29-5.24-1.28-5.24-5.68 0-1.25.45-2.28 1.19-3.08-.12-.29-.51-1.46.11-3.04 0 0 .96-.31 3.15 1.18a10.9 10.9 0 0 1 5.74 0c2.18-1.49 3.14-1.18 3.14-1.18.63 1.58.24 2.75.12 3.04.74.8 1.19 1.83 1.19 3.08 0 4.41-2.69 5.38-5.25 5.67.41.35.78 1.05.78 2.13v3.16c0 .3.2.66.8.55A11.5 11.5 0 0 0 23.5 12C23.5 5.65 18.35.5 12 .5z"/>', '#9E9E9E');
    if (/mobile|phone|call/.test(l)) return svg('<path d="M6.62 10.79a15.05 15.05 0 0 0 6.59 6.59l2.2-2.2a1 1 0 0 1 1.02-.24c1.12.37 2.33.57 3.57.57a1 1 0 0 1 1 1V20a1 1 0 0 1-1 1C10.85 21 3 13.15 3 3.99A1 1 0 0 1 4 3h3.5a1 1 0 0 1 1 1c0 1.25.2 2.45.57 3.57a1 1 0 0 1-.25 1.02l-2.2 2.2z"/>', '#6750A4');
    if (l.indexOf('facebook') !== -1) return svg('<path d="M22 12a10 10 0 1 0-11.56 9.88v-6.99H7.9V12h2.54V9.8c0-2.5 1.49-3.89 3.77-3.89 1.09 0 2.24.2 2.24.2v2.46h-1.26c-1.24 0-1.63.77-1.63 1.56V12h2.78l-.44 2.89h-2.34v6.99A10 10 0 0 0 22 12z"/>', '#1877F2');
    if (l.indexOf('telegram') !== -1) return svg('<path d="M9.78 18.65l.28-4.23 7.68-6.92c.34-.31-.07-.46-.52-.19L7.74 13.3 3.64 12c-.88-.25-.89-.86.2-1.3l15.97-6.16c.73-.33 1.43.18 1.15 1.3l-2.72 12.81c-.19.91-.74 1.13-1.5.71l-4.06-3-1.9 1.86c-.19.19-.36.35-.7.35z"/>', '#0088CC');
    if (l.indexOf('email') !== -1 || l.indexOf('mail') !== -1) return svg('<path d="M20 4H4a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V6a2 2 0 0 0-2-2zm0 4-8 5-8-5V6l8 5 8-5z"/>', '#6750A4');
    if (l.indexOf('twitter') !== -1 || /^\s*x\s*$/.test(l)) return svg('<path d="M18.9 2H22l-6.8 7.8L23 22h-6.2l-4.9-6.4L6.3 22H3.2l7.3-8.3L2 2h6.4l4.4 5.8L18.9 2zm-1.1 18h1.7L7.3 3.8H5.5L17.8 20z"/>', '#6750A4');
    if (l.indexOf('website') !== -1 || l.indexOf('web') !== -1) return svg('<path d="M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20zm6.93 6h-2.95a15.5 15.5 0 0 0-1.38-3.56A8 8 0 0 1 18.93 8zM12 4.04c.83 1.2 1.48 2.53 1.91 3.96h-3.82A13.6 13.6 0 0 1 12 4.04zM4.26 14a8.1 8.1 0 0 1 0-4h3.38a16.6 16.6 0 0 0 0 4H4.26zm.81 2h2.95c.32 1.25.78 2.45 1.38 3.56A8 8 0 0 1 5.07 16zm2.95-8H5.07a8 8 0 0 1 4.33-3.56A15.5 15.5 0 0 0 8.02 8zM12 19.96a13.6 13.6 0 0 1-1.91-3.96h3.82A13.6 13.6 0 0 1 12 19.96zM14.34 14H9.66a14.7 14.7 0 0 1 0-4h4.68a14.7 14.7 0 0 1 0 4zm.26 5.56c.6-1.11 1.06-2.31 1.38-3.56h2.95a8 8 0 0 1-4.33 3.56zM16.36 14a16.6 16.6 0 0 0 0-4h3.38a8.1 8.1 0 0 1 0 4h-3.38z"/>', '#6750A4');
    if (l.indexOf('location') !== -1 || l.indexOf('address') !== -1) return svg('<path d="M12 2a7 7 0 0 0-7 7c0 5.25 7 13 7 13s7-7.75 7-13a7 7 0 0 0-7-7zm0 9.5A2.5 2.5 0 1 1 12 6.5a2.5 2.5 0 0 1 0 5z"/>', '#6750A4');
    return svg('<path d="M12 12a2 2 0 1 0 0 4 2 2 0 0 0 0-4zm7 4h1a1 1 0 0 0 1-1v-6a1 1 0 0 0-1-1h-1a1 1 0 0 1-1-1 2 2 0 0 0-2-2H8a2 2 0 0 0-2 2 1 1 0 0 1-1 1H4a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h1a1 1 0 0 1 1 1 2 2 0 0 0 2 2h8a2 2 0 0 0 2-2 1 1 0 0 1 1-1z"/>', '#6750A4');
  }

  function openAbout() {
    $('modalClose').style.display = 'none';
    $('mIcon').src = 'icons/icon.png';
    $('mDownload').style.display = '';
    $('mDownload').textContent = 'Get Android App';
    $('mDownload').href = 'https://github.com/mhasanbogura/appstore/releases';
    var s = state.storeApp;
    $('mName').textContent = 'App Store';
    $('mPkg').textContent = 'com.mahmuduls.appstore';
    $('mPkg').style.display = '';
    $('mVer').textContent = s ? 'v' + s.versionName : '';
    $('mDesc').textContent = 'Loading description...';
    $('mDesc').scrollTop = 0;
    $('modal').hidden = false;
    document.body.style.overflow = 'hidden';
    findFileByPrefix(ROOT_FOLDER, 'App Store_', '.md').then(function (f) {
      if (!f) throw new Error('no md');
      return fetchMd(f.id);
    }).then(function (t) {
      var clean = (t || '').trim();
      $('mDesc').innerHTML = clean ? renderMd(clean) : '<p>No description.</p>';
    }).catch(function () {
      $('mDesc').innerHTML = '<p>A modern app store that syncs apps from Google Drive. Browse, download, install, and manage app updates, all in one convenient place.</p>';
    });
  }

  function openContact() {
    $('modalClose').style.display = 'none';
    $('mIcon').src = 'icons/icon.png';
    $('mDownload').style.display = 'none';
    $('mName').textContent = 'Contact Developer';
    $('mPkg').textContent = '';
    $('mPkg').style.display = '';
    $('mVer').textContent = '';
    $('mDesc').innerHTML = 'Loading...';
    $('mDesc').scrollTop = 0;
    $('modal').hidden = false;
    document.body.style.overflow = 'hidden';
    findFileByName(ROOT_FOLDER, 'Contact.md').then(function (f) {
      if (!f) throw new Error('no contact');
      return fetchMd(f.id);
    }).then(function (t) {
      var entries = parseContactMd(t || '');
      var nameE = entries.find(function (e) { return e.label.toLowerCase() === 'name'; });
      var descE = entries.find(function (e) { return e.label.toLowerCase() === 'description'; });
      if (nameE) $('mName').textContent = nameE.value;
      // Same layout as the app's Contact dialog: name as title, description,
      // then one full-width button per contact entry.
      var html = '';
      if (descE) html += '<p class="contact-desc">' + esc(descE.value) + '</p>';
      html += entries.filter(function (e) {
        var l = e.label.toLowerCase();
        return l !== 'name' && l !== 'developer' && l !== 'description';
      }).map(function (e) {
        return '<a class="btn-outline contact-btn" href="' + esc(contactHref(e.label, e.value)) + '" target="_blank" rel="noopener">' + contactIcon(e.label) + '<span>' + esc(e.label) + '</span></a>';
      }).join('');
      $('mDesc').innerHTML = html || 'No contact info.';
    }).catch(function () { $('mDesc').textContent = 'Contact info not available.'; });
  }

  function shareApp() {
    var text = 'Check out App Store — A modern app store that syncs apps from Google Drive. Browse, download, install, and manage app updates, all in one convenient place.\n\nDownload: https://u2l.ai/AppStore';
    if (navigator.share) {
      navigator.share({ title: 'App Store', text: text }).catch(function () {});
    } else if (navigator.clipboard) {
      navigator.clipboard.writeText(text).then(function () { toast('Share text copied'); }, function () { toast('Copy failed'); });
    } else {
      toast('Sharing not supported');
    }
  }
  function setTheme(t) {
    document.documentElement.setAttribute('data-theme', t);
    try { localStorage.setItem('appstore-theme', t); } catch (e) {}
    var dt = $('darkToggle');
    if (dt) dt.checked = (t === 'dark');
    document.querySelectorAll('#themeRow .theme-btn').forEach(function (b) {
      b.classList.toggle('active', b.getAttribute('data-theme') === t);
    });
  }

  var currentView = 'home';
  function show(view, push) {
    currentView = view;
    $('view-home').hidden = view !== 'home';
    $('view-settings').hidden = view !== 'settings';
    // Settings has its own "Settings" heading, like the app's Settings tab.
    document.querySelector('.topbar').hidden = view === 'settings';
    $('btnSettings').style.opacity = view === 'settings' ? '0.45' : '1';
    window.scrollTo(0, 0);
    if (push !== false) {
      var h = view === 'settings' ? '#/settings' : '#/';
      if (location.hash !== h) location.hash = h;
    }
  }
  window.addEventListener('hashchange', function () {
    show(location.hash === '#/settings' ? 'settings' : 'home', false);
  });

  // ---------- events ----------
  document.querySelectorAll('.chip').forEach(function (c) {
    c.addEventListener('click', function () {
      document.querySelectorAll('.chip').forEach(function (x) { x.classList.remove('active'); });
      c.classList.add('active');
      state.platform = c.getAttribute('data-platform');
      loadApps();
    });
  });

  var searchT = null;
  $('searchInput').addEventListener('input', function (e) {
    clearTimeout(searchT);
    searchT = setTimeout(function () { state.query = e.target.value; render(); }, 250);
  });

  // Force load: retry app icons with a short backoff when Drive rate-limits them.
  $('appList').addEventListener('error', function (e) {
    var img = e.target;
    if (!img || img.tagName !== 'IMG' || img.className.indexOf('app-icon') === -1) return;
    var tries = parseInt(img.getAttribute('data-retries') || '0', 10);
    var wait = [2000, 5000, 10000];
    if (tries >= wait.length) return;
    img.setAttribute('data-retries', tries + 1);
    var base = img.getAttribute('data-url') || img.getAttribute('src');
    setTimeout(function () {
      img.src = base + (base.indexOf('?') === -1 ? '?' : '&') + 'retry=' + (tries + 1);
    }, wait[tries]);
  }, true);

  $('appList').addEventListener('click', function (e) {
    if (e.target.closest('a')) return; // let Download link work
    var card = e.target.closest('.app-card');
    if (!card) return;
    var app = (render._list || [])[parseInt(card.getAttribute('data-i'), 10)];
    if (app) openModal(app);
  });

  $('modalClose').addEventListener('click', closeModal);
  $('modal').addEventListener('click', function (e) { if (e.target === $('modal')) closeModal(); });
  document.addEventListener('keydown', function (e) {
    if (e.key !== 'Escape') return;
    if (!$('modal').hidden) { closeModal(); return; }
    // Settings has no back button: Escape (or browser Back) returns home.
    if (currentView === 'settings') show('home');
  });

  var btnRefresh = $('btnRefresh');
  btnRefresh.addEventListener('click', function () {
    btnRefresh.classList.add('spinning');
    loadApps();
    setTimeout(function () { btnRefresh.classList.remove('spinning'); }, 1200);
  });

  $('btnSettings').addEventListener('click', function () {
    show(currentView === 'settings' ? 'home' : 'settings');
  });
  $('btnBrand').addEventListener('click', function () { show('home'); });

  var darkToggle = $('darkToggle');
  if (darkToggle) {
    darkToggle.addEventListener('change', function () {
      setTheme(darkToggle.checked ? 'dark' : 'light');
    });
  }

  $('rowAbout').addEventListener('click', openAbout);
  $('rowContact').addEventListener('click', openContact);

  // ---------- init (no login), default Light ----------
  var savedTheme = 'light';
  try {
    var st = localStorage.getItem('appstore-theme');
    savedTheme = (st === 'dark') ? 'dark' : 'light';
  } catch (e) {}
  setTheme(savedTheme);
  show(location.hash === '#/settings' ? 'settings' : 'home', false);
  loadApps();
})();
