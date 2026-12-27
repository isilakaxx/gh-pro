(function () {
  var state = { running: false, proxy: false, port: 0, best: [], log: [], queries: 0 };

  function $(id) { return document.getElementById(id); }

  function esc(s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }

  function toast(text) {
    var t = $('toast');
    t.textContent = text;
    t.classList.add('show');
    clearTimeout(t._timer);
    t._timer = setTimeout(function () { t.classList.remove('show'); }, 1800);
  }

  function sparkle(anchor) {
    if (!anchor) return;
    var r = anchor.getBoundingClientRect();
    var cx = r.left + r.width / 2, cy = r.top + r.height / 2;
    for (var i = 0; i < 8; i++) {
      (function (i) {
        var p = document.createElement('span');
        var ang = (i / 8) * Math.PI * 2;
        var dist = 16 + (i % 2) * 8;
        p.style.cssText = 'position:fixed;left:0;top:0;width:5px;height:5px;border-radius:50%;pointer-events:none;z-index:9999;background:#10B981;box-shadow:0 0 8px rgba(16,185,129,0.75);transform:translate3d(' + cx + 'px,' + cy + 'px,0) scale(1);transition:transform 360ms cubic-bezier(0.22,1,0.36,1),opacity 360ms ease;';
        document.body.appendChild(p);
        requestAnimationFrame(function () {
          p.style.transform = 'translate3d(' + (cx + Math.cos(ang) * dist) + 'px,' + (cy + Math.sin(ang) * dist) + 'px,0) scale(0.2)';
          p.style.opacity = '0';
        });
        setTimeout(function () { p.remove(); }, 380);
      })(i);
    }
  }

  function rippleFrom(anchor) {
    if (!anchor) return;
    var r = anchor.getBoundingClientRect();
    var cx = r.left + r.width / 2;
    var cy = r.top + r.height / 2;
    var fx = document.createElement('div');
    fx.className = 'ripple-fx';
    document.body.appendChild(fx);
    for (var i = 0; i < 3; i++) {
      (function (i) {
        var ring = document.createElement('span');
        ring.className = 'ripple-ring' + (i === 1 ? ' tinted' : '');
        ring.style.left = cx + 'px';
        ring.style.top = cy + 'px';
        var size = i === 0 ? 120 : (i === 1 ? 190 : 260);
        ring.style.width = size + 'px';
        ring.style.height = size + 'px';
        ring.style.animationDelay = (i * 70) + 'ms';
        fx.appendChild(ring);
      })(i);
    }
    setTimeout(function () { fx.remove(); }, 1000);
  }

  function render() {
    var running = state.running;
    var chip = $('statusChip');
    chip.className = 'status-chip' + (running ? ' on' : '');
    $('statusText').textContent = running ? '加速运行中' : '未启动';
    $('toggleBtn').textContent = running ? '停止加速' : '开始加速';
    $('toggleBtn').className = 'hero-btn' + (running ? ' stop' : '');
    $('heroPill').textContent = running ? '运行中' : '已停止';
    $('heroPill').className = 'hero-pill' + (running ? '' : ' off');

    var best = state.best;
    var ip = best.length ? best[0].ip : '—';
    if ($('heroIp').textContent !== ip) {
      $('heroIp').textContent = ip;
      $('heroIp').classList.add('rolling');
      setTimeout(function () { $('heroIp').classList.remove('rolling'); }, 170);
    }
    $('heroMs').textContent = best.length && best[0].ms ? best[0].ms : '';
    $('heroDomain').textContent = best.length ? best[0].domain : '尚无线路，打开 GitHub 后自动测速';
    $('heroQueries').textContent = String(state.queries);

    // 线路列表
    var list = $('lineList');
    if (!best.length) {
      list.innerHTML = '<div class="empty">还没有测速结果。打开 GitHub 页面，或点「重新测速」。</div>';
    } else {
      list.innerHTML = best.map(function (b) {
        var ms = b.ms == null ? '' : b.ms + ' ms';
        return '<div class="row" data-domain="' + esc(b.domain) + '">' +
          '<span class="row-domain">' + esc(b.domain) + '</span>' +
          '<span class="row-ip">' + esc(b.ip || '—') + '</span>' +
          '<span class="row-ms' + (b.ms == null ? ' fail' : '') + '">' + esc(ms || '未测速') + '</span>' +
          '</div>';
      }).join('');
      Array.prototype.forEach.call(list.querySelectorAll('.row'), function (row) {
        row.addEventListener('click', function () { toast('线路详情：' + row.getAttribute('data-domain')); });
      });
    }

    // 本地代理
    var proxy = state.proxy;
    $('proxyBtn').textContent = proxy ? '停止代理' : '启动代理';
    $('proxyBtn').className = 'mini-btn' + (proxy ? ' on' : '');
    $('proxyAddr').textContent = '127.0.0.1:' + (proxy ? state.port : 38457);
    $('proxyHelp').textContent = proxy
      ? '浏览器或工具的 HTTP 代理填这个地址；HTTPS 会自动走 CONNECT。'
      : '启动后浏览器或工具把 HTTP 代理指向 127.0.0.1:' + (state.port || 38457) + '，失败时自动换 IP 重试。';

    // 日志
    var logBox = $('logBox');
    if (!state.log.length) {
      logBox.innerHTML = '<div class="empty">暂无日志。</div>';
    } else {
      logBox.innerHTML = state.log.slice(-60).map(function (l) {
        var m = /^(\d{2}:\d{2}:\d{2})\s+(.*)$/.exec(l);
        if (m) {
          return '<div class="log-line"><span class="log-time">' + esc(m[1]) + '</span><span>' + esc(m[2]) + '</span></div>';
        }
        return '<div class="log-line"><span>' + esc(l) + '</span></div>';
      }).join('');
      logBox.scrollTop = logBox.scrollHeight;
    }
  }

  // Native 桥（Android）与预览模式
  var bridge = window.GHXApp || null;
  if (bridge) {
    window.GHXUpdate = function (s) {
      if (s) {
        state = s;
        render();
      }
    };
  }

  // 预览数据
  if (!bridge) {
    state = {
      running: true,
      proxy: true,
      port: 38457,
      queries: 128,
      best: [
        { domain: 'github.com', ip: '20.205.243.166', ms: 128 },
        { domain: 'api.github.com', ip: '20.205.243.168', ms: 96 },
        { domain: 'raw.githubusercontent.com', ip: '185.199.109.133', ms: 64 }
      ],
      log: ['21:53:47 本地代理已启动：127.0.0.1:38457', '21:55:17 加速已启动，DNS 接管地址 10.111.111.2']
    };
  }

  $('toggleBtn').addEventListener('click', function () {
    state.running = !state.running;
    if (bridge) bridge.toggleDns();
    this.classList.remove('droplet');
    void this.offsetWidth;
    this.classList.add('droplet');
    rippleFrom(this);
    sparkle($('statusChip'));
    if (!state.running) {
      var stamp = $('heroStamp');
      var d = new Date();
      stamp.textContent = '完成于 ' + String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0');
      stamp.classList.add('show');
    } else {
      $('heroStamp').classList.remove('show');
    }
    render();
  });

  var openLink = $('openGithub');
  if (openLink) {
    openLink.addEventListener('click', function (e) {
      e.preventDefault();
      if (bridge && bridge.openGithub) bridge.openGithub();
      else window.open('https://github.com', '_blank', 'noopener');
    });
  }

  $('proxyBtn').addEventListener('click', function () {
    state.proxy = !state.proxy;
    if (bridge) bridge.toggleProxy();
    render();
  });

  $('refreshBtn').addEventListener('click', function () {
    if (bridge) bridge.refresh();
    else render();
  });

  // Dock 导航（单页：滚动到对应区域）
  Array.prototype.forEach.call(document.querySelectorAll('.dock-item'), function (item) {
    item.addEventListener('click', function () {
      Array.prototype.forEach.call(document.querySelectorAll('.dock-item'), function (x) { x.classList.remove('active'); });
      item.classList.add('active');
      var target = item.getAttribute('data-target');
      var el = $(target);
      if (el) el.scrollIntoView({ behavior: 'smooth', block: 'start' });
    });
  });

  // 棱镜开屏
  setTimeout(function () {
    var splash = $('launch');
    if (splash) splash.classList.add('gone');
    setTimeout(function () { if (splash) splash.remove(); }, 360);
  }, 560);

  render();
  // 状态由原生每秒调用 window.GHXUpdate(obj) 推送
})();
