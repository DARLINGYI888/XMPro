(() => {
  const $ = (sel) => document.querySelector(sel);
  const $$ = (sel) => Array.from(document.querySelectorAll(sel));

  const state = {
    view: 'discover',
    prevView: 'discover',
    bootstrap: null,
    channels: [],
    activeChannelId: null,
    activeTabId: null,
    rankings: [],
    activeRanking: null,
    searchKind: 'album',
    searchQuery: '',
    searchPage: 1,
    listeningTab: 'subscriptions',
    album: null,
    albumPage: 1,
    albumAsc: true,
    albumSubscribed: false,
    queue: [],
    queueIndex: -1,
    currentTrack: null,
    currentRequiresReward: false,
    playStartedAt: 0,
    lastSyncAt: 0,
    lastUsageTickAt: 0,
    sleepMode: 0, // 0 off, >0 minutes, -1 end of track
    sleepDeadline: 0,
    seeking: false,
    restoredPosSec: 0,
    loadingAudio: false,
  };

  const audio = $('#audio-el');
  let toastTimer = null;

  function toast(msg) {
    const el = $('#toast');
    el.textContent = msg;
    el.classList.remove('hidden');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.classList.add('hidden'), 2800);
  }

  async function api(url, opts = {}) {
    const res = await fetch(url, {
      headers: opts.rawBody ? {} : { 'Content-Type': 'application/json' },
      ...opts,
    });
    const text = await res.text();
    let data = {};
    try { data = text ? JSON.parse(text) : {}; } catch (_) {}
    if (!res.ok) {
      throw new Error(data.message || `请求失败 (${res.status})`);
    }
    return data;
  }

  function esc(s) {
    return String(s ?? '').replace(/[&<>"']/g, (c) => ({
      '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
    }[c]));
  }

  function fmtTime(sec) {
    if (!Number.isFinite(sec) || sec < 0) return '00:00';
    const s = Math.floor(sec);
    const h = Math.floor(s / 3600);
    const m = Math.floor((s % 3600) / 60);
    const r = s % 60;
    const pad = (n) => String(n).padStart(2, '0');
    return h > 0 ? `${h}:${pad(m)}:${pad(r)}` : `${pad(m)}:${pad(r)}`;
  }

  function fmtQuota(sec) {
    if (sec < 0) return '未查询';
    const h = Math.floor(sec / 3600);
    const m = Math.floor((sec % 3600) / 60);
    return h > 0 ? `${h}小时${m}分` : `${m}分钟`;
  }

  function applyTheme(mode) {
    const prefersDark = window.matchMedia('(prefers-color-scheme: dark)').matches;
    const dark = mode === 'dark' || (mode === 'system' && prefersDark);
    document.documentElement.setAttribute('data-theme', dark ? 'dark' : 'light');
  }

  function switchView(name) {
    if (name !== 'album') state.prevView = name;
    state.view = name;
    $$('.view').forEach((v) => v.classList.toggle('active', v.id === `view-${name}`));
    $$('.nav-item').forEach((b) => b.classList.toggle('active', b.dataset.view === name));
    if (name === 'history') loadHistoryView();
    if (name === 'listening') loadListeningTab(state.listeningTab);
    if (name === 'settings') renderSettings();
  }

  function updateAccountPill() {
    const accounts = state.bootstrap?.accounts || [];
    const active = accounts.find((a) => a.active) || accounts[0];
    const pill = $('#account-pill');
    if (!active) {
      pill.textContent = '未登录 · 点击导入 Cookie';
      return;
    }
    const name = active.nickname || `UID ${active.uid}`;
    const q = active.remainingSeconds >= 0 ? ` · ${fmtQuota(active.remainingSeconds)}` : '';
    pill.textContent = `${name}${q}`;
  }

  // ----------------------------------------------------------------- Discover

  async function loadChannels() {
    try {
      const data = await api('/api/home/channels');
      state.channels = [{ pageId: -100, title: '排行榜' }, ...(data.channels || [])];
      renderChannelChips();
      const first = state.channels.find((c) => c.pageId > 0) || state.channels[0];
      if (first) selectChannel(first.pageId);
    } catch (e) {
      $('#discover-body').innerHTML = `<div class="empty-state">加载频道失败：${esc(e.message)}</div>`;
    }
  }

  function renderChannelChips() {
    const bar = $('#channel-chips');
    bar.innerHTML = state.channels.map((c) =>
      `<button class="chip ${c.pageId === state.activeChannelId ? 'active' : ''}" data-ch="${c.pageId}">${esc(c.title)}</button>`
    ).join('');
    bar.querySelectorAll('.chip').forEach((btn) => {
      btn.onclick = () => selectChannel(Number(btn.dataset.ch));
    });
  }

  async function selectChannel(pageId, tabId = null) {
    state.activeChannelId = pageId;
    state.activeTabId = tabId;
    renderChannelChips();
    $('#sub-tab-chips').innerHTML = '';
    $('#discover-body').innerHTML = '<div class="empty-state">加载中…</div>';
    if (pageId === -100) {
      await loadRankings();
      return;
    }
    try {
      const q = tabId ? `?pageId=${pageId}&tabId=${tabId}` : `?pageId=${pageId}`;
      const data = await api(`/api/home/content${q}`);
      if (data.tabs && data.tabs.length > 0) {
        $('#sub-tab-chips').innerHTML = data.tabs.map((t) =>
          `<button class="chip ${t.tabId === tabId ? 'active' : ''}" data-tab="${t.tabId}">${esc(t.title)}</button>`
        ).join('');
        $('#sub-tab-chips').querySelectorAll('.chip').forEach((b) => {
          b.onclick = () => selectChannel(pageId, Number(b.dataset.tab));
        });
      }
      renderSections(data.sections || []);
    } catch (e) {
      $('#discover-body').innerHTML = `<div class="empty-state">加载失败：${esc(e.message)}</div>`;
    }
  }

  async function loadRankings() {
    try {
      if (state.rankings.length === 0) {
        const data = await api('/api/home/rankings');
        state.rankings = data.rankings || [];
      }
      if (state.rankings.length === 0) {
        $('#discover-body').innerHTML = '<div class="empty-state">暂无排行榜数据</div>';
        return;
      }
      const target = state.activeRanking || state.rankings[0];
      state.activeRanking = target;
      $('#sub-tab-chips').innerHTML = state.rankings.slice(0, 16).map((r) =>
        `<button class="chip ${r.key === target.key ? 'active' : ''}" data-rkey="${esc(r.key)}">${esc(r.title)}</button>`
      ).join('');
      $('#sub-tab-chips').querySelectorAll('.chip').forEach((b) => {
        b.onclick = () => {
          state.activeRanking = state.rankings.find((x) => x.key === b.dataset.rkey);
          loadRankings();
        };
      });
      const qs = new URLSearchParams({ id: target.id, key: target.key, title: target.title, page: '1' });
      const res = await api(`/api/home/ranking-albums?${qs}`);
      renderSections([{ title: target.title, albums: res.albums || [] }]);
    } catch (e) {
      $('#discover-body').innerHTML = `<div class="empty-state">加载排行榜失败：${esc(e.message)}</div>`;
    }
  }

  function renderSections(sections) {
    if (!sections.length) {
      $('#discover-body').innerHTML = '<div class="empty-state">暂无内容</div>';
      return;
    }
    $('#discover-body').innerHTML = sections.map((s) => `
      <div class="section-title">${esc(s.title || '推荐')}</div>
      <div class="album-grid">
        ${(s.albums || []).map((a) => albumCardHtml(a)).join('')}
      </div>
    `).join('');
    bindAlbumCards($('#discover-body'));
  }

  function albumCardHtml(a) {
    const sub = [a.artist, a.total > 0 ? `${a.total}集` : ''].filter(Boolean).join(' · ');
    return `
      <div class="album-card" data-album-id="${esc(a.id)}">
        <img class="album-cover" src="${esc(a.coverUrl || '')}" loading="lazy" referrerpolicy="no-referrer" alt="" />
        <div class="album-meta">
          <div class="album-name">${esc(a.title)}</div>
          <div class="album-sub">${esc(sub || '专辑')}</div>
        </div>
      </div>`;
  }

  function bindAlbumCards(root) {
    root.querySelectorAll('.album-card[data-album-id]').forEach((el) => {
      el.onclick = () => openAlbum(el.dataset.albumId);
    });
  }

  // ------------------------------------------------------------------- Search

  async function doSearch(page = 1) {
    const q = $('#search-input').value.trim();
    if (!q) return toast('请输入关键词');
    state.searchQuery = q;
    state.searchPage = page;
    $('#search-body').innerHTML = '<div class="empty-state">搜索中…</div>';
    try {
      const qs = new URLSearchParams({ q, kind: state.searchKind, page: String(page) });
      const data = await api(`/api/search?${qs}`);
      if (data.kind === 'album') {
        const list = data.albums || [];
        if (!list.length) {
          $('#search-body').innerHTML = '<div class="empty-state">没有找到相关专辑</div>';
          return;
        }
        $('#search-body').innerHTML = `
          <div class="album-grid">${list.map(albumCardHtml).join('')}</div>
          ${pagerHtml(page, data.total, data.pageSize, 'search')}`;
        bindAlbumCards($('#search-body'));
      } else {
        const list = data.tracks || [];
        if (!list.length) {
          $('#search-body').innerHTML = '<div class="empty-state">没有找到相关声音</div>';
          return;
        }
        $('#search-body').innerHTML = `
          <div class="list-col">${list.map((t, i) => trackRowHtml(t, i)).join('')}</div>
          ${pagerHtml(page, data.total, data.pageSize, 'search')}`;
        bindTrackRows($('#search-body'), list, null, true);
      }
      bindPager($('#search-body'), (p) => doSearch(p));
    } catch (e) {
      $('#search-body').innerHTML = `<div class="empty-state">搜索失败：${esc(e.message)}</div>`;
    }
  }

  function pagerHtml(page, total, pageSize, id) {
    const maxPage = Math.max(1, Math.ceil((total || 0) / (pageSize || 20)));
    if (maxPage <= 1) return '';
    return `<div class="form-row" style="margin-top:16px;justify-content:center;">
      <button class="btn btn-tonal" data-page="${page - 1}" ${page <= 1 ? 'disabled' : ''}>上一页</button>
      <span class="muted">第 ${page} / ${maxPage} 页</span>
      <button class="btn btn-tonal" data-page="${page + 1}" ${page >= maxPage ? 'disabled' : ''}>下一页</button>
    </div>`;
  }

  function bindPager(root, onPage) {
    root.querySelectorAll('[data-page]').forEach((b) => {
      b.onclick = () => { if (!b.disabled) onPage(Number(b.dataset.page)); };
    });
  }

  // -------------------------------------------------------------------- Album

  async function openAlbum(albumId, page = 1, focusTrackNumber = null) {
    state.albumPage = page;
    switchView('album');
    $('#album-body').innerHTML = '<div class="empty-state">正在加载专辑…</div>';
    try {
      const fetchAlbumPage = async (p) => {
        const qs = new URLSearchParams({
          id: String(albumId),
          page: String(p),
          pageSize: '100',
          asc: String(state.albumAsc),
        });
        return api(`/api/album?${qs}`);
      };
      let data = await fetchAlbumPage(page);
      if (focusTrackNumber && !data.tracks.some((t) => String(t.number) === String(focusTrackNumber))) {
        try {
          const t = state.currentTrack;
          const cqs = new URLSearchParams({
            albumId: String(albumId),
            trackId: String(focusTrackNumber),
            title: String(t?.title || ''),
          });
          const ctx = await api(`/api/album/context?${cqs}`);
          if (Array.isArray(ctx.tracks) && ctx.tracks.length) {
            const exactOrd = (Math.max(1, ctx.page || 1) - 1) * (ctx.pageSize || 200) + (ctx.index || 0) + 1;
            const exactPage = Math.max(1, Math.floor((exactOrd - 1) / 100) + 1);
            if (exactPage !== page) {
              state.albumPage = exactPage;
              data = await fetchAlbumPage(exactPage);
            }
          }
        } catch (_) {
          // Keep initial page if context lookup fails
        }
      }
      state.album = data;
      $('#album-header-title').textContent = data.album.title || '专辑详情';
      $('#btn-album-order').textContent = state.albumAsc ? '正序' : '倒序';
      renderAlbum(data, focusTrackNumber);
    } catch (e) {
      $('#album-body').innerHTML = `<div class="empty-state">加载专辑失败：${esc(e.message)}</div>`;
    }
  }

  async function openAlbumAtCurrentTrack() {
    const t = state.currentTrack;
    if (!t?.album_id) return;
    state.albumAsc = true;
    let ord = Number(t.order_no || t.episode || 0);
    if (!ord && t.title) {
      const m = t.title.match(/第\s*(\d+)\s*[集章回话讲期]/);
      if (m) ord = Number(m[1]);
    }
    const page = ord > 0 ? Math.floor((ord - 1) / 100) + 1 : 1;
    await openAlbum(t.album_id, page, t.number);
  }

  function renderAlbum(data, focusTrackNumber = null) {
    const a = data.album;
    const total = data.total || a.total || data.tracks.length;
    const ranges = [];
    const totalPages = Math.max(1, Math.ceil(total / 100));
    for (let p = 1; p <= totalPages; p++) {
      const start = (p - 1) * 100 + 1;
      const end = Math.min(total, p * 100);
      ranges.push(`<button class="range-btn ${p === data.page ? 'active' : ''}" data-apage="${p}">${start}-${end}</button>`);
    }
    const fallbackCover = (data.tracks.find((t) => t.cover_url)?.cover_url)
      || (state.currentTrack && String(state.currentTrack.album_id) === String(a.id) ? state.currentTrack.cover_url : '')
      || '';
    const coverUrl = a.coverUrl || fallbackCover;
    $('#album-body').innerHTML = `
      <div class="album-hero">
        <img src="${esc(coverUrl)}" referrerpolicy="no-referrer" alt="" />
        <div class="album-hero-info">
          <h2 class="album-hero-title">${esc(a.title)}</h2>
          <div class="muted">${esc(a.artist || '未知主播')} · 共 ${total} 集</div>
          <div class="album-hero-desc">${esc(a.intro || '暂无简介')}</div>
        </div>
      </div>
      <div class="range-grid">${ranges.join('')}</div>
      <div class="list-col">
        ${data.tracks.map((t, i) => trackRowHtml(t, i)).join('')}
      </div>
    `;
    $('#album-body').querySelectorAll('[data-apage]').forEach((b) => {
      b.onclick = () => openAlbum(a.id, Number(b.dataset.apage));
    });
    bindTrackRows($('#album-body'), data.tracks);
    if (focusTrackNumber) {
      const idx = data.tracks.findIndex((t) => String(t.number) === String(focusTrackNumber));
      if (idx >= 0) {
        const row = $('#album-body').querySelector(`.list-row[data-tidx="${idx}"]`);
        if (row) {
          requestAnimationFrame(() => row.scrollIntoView({ behavior: 'smooth', block: 'center' }));
        }
      }
    }
  }

  function trackRowHtml(t, idx, extraSub = '') {
    const active = state.currentTrack && state.currentTrack.number === t.number;
    const num = t.order_no ?? t.episode ?? (idx + 1);
    const dur = t.duration > 0 ? fmtTime(t.duration) : '';
    const sub = [t.album || t.artist, dur, extraSub].filter(Boolean).join(' · ');
    return `
      <div class="list-row ${active ? 'playing' : ''}" data-tidx="${idx}">
        <span class="row-num">${esc(num)}</span>
        <div class="row-main">
          <div class="row-title">${esc(t.title)}</div>
          <div class="row-sub">${esc(sub)}</div>
        </div>
      </div>`;
  }

  function bindTrackRows(root, tracks, startPosMap = null, loadAlbumQueue = false) {
    root.querySelectorAll('.list-row[data-tidx]').forEach((el) => {
      el.onclick = () => {
        const idx = Number(el.dataset.tidx);
        const startSec = startPosMap ? (startPosMap[idx] || 0) : 0;
        if (loadAlbumQueue) {
          playTrackInAlbum(tracks[idx], startSec);
        } else {
          playFromQueue(tracks, idx, startSec);
        }
      };
    });
  }

  async function playTrackInAlbum(track, startSec = 0) {
    if (!track) return;
    const playingNumber = track.number;
    playFromQueue([track], 0, startSec, true);
    if (!track.album_id) return;
    try {
      const qs = new URLSearchParams({
        albumId: String(track.album_id),
        trackId: String(track.number),
        title: String(track.title || ''),
      });
      const ctx = await api(`/api/album/context?${qs}`);
      if (state.currentTrack && state.currentTrack.number === playingNumber && Array.isArray(ctx.tracks) && ctx.tracks.length) {
        state.queue = ctx.tracks;
        state.queueIndex = Math.min(Math.max(ctx.index || 0, 0), ctx.tracks.length - 1);
        renderQueueDrawer();
        persistSession((audio.currentTime || startSec) * 1000);
      }
    } catch (_) {
      // Keep single-track queue if album context cannot be loaded
    }
  }

  // ---------------------------------------------------------------- Listening

  async function loadHistoryView() {
    const body = $('#history-body');
    if (!state.bootstrap?.activeAccount) {
      body.innerHTML = '<div class="empty-state">请先在「账号与设置」中导入 Cookie 登录</div>';
      return;
    }
    body.innerHTML = '<div class="empty-state">加载中…</div>';
    try {
      const data = await api('/api/listening/history?limit=80');
      const items = data.items || [];
      if (!items.length) { body.innerHTML = '<div class="empty-state">暂无收听历史</div>'; return; }
      const tracks = items.map((x) => x.track);
      const posMap = items.map((x) => x.positionSeconds || 0);
      body.innerHTML = `<div class="list-col">${items.map((x, i) =>
        trackRowHtml(x.track, i, `听到 ${fmtTime(x.positionSeconds)}`)
      ).join('')}</div>`;
      bindTrackRows(body, tracks, posMap, true);
    } catch (e) {
      body.innerHTML = `<div class="empty-state">加载失败：${esc(e.message)}</div>`;
    }
  }

  async function loadListeningTab(tab) {
    state.listeningTab = tab;
    $$('#listening-tabs .chip').forEach((c) => c.classList.toggle('active', c.dataset.tab === tab));
    const body = $('#listening-body');
    if (tab === 'bookmarks') {
      renderBookmarks();
      return;
    }
    if (!state.bootstrap?.activeAccount) {
      body.innerHTML = '<div class="empty-state">请先在「账号与设置」中导入 Cookie 登录</div>';
      return;
    }
    body.innerHTML = '<div class="empty-state">加载中…</div>';
    try {
      if (tab === 'history') {
        const data = await api('/api/listening/history?limit=80');
        const items = data.items || [];
        if (!items.length) { body.innerHTML = '<div class="empty-state">暂无收听历史</div>'; return; }
        const tracks = items.map((x) => x.track);
        const posMap = items.map((x) => x.positionSeconds || 0);
        body.innerHTML = `<div class="list-col">${items.map((x, i) =>
          trackRowHtml(x.track, i, `听到 ${fmtTime(x.positionSeconds)}`)
        ).join('')}</div>`;
        bindTrackRows(body, tracks, posMap, true);
      } else if (tab === 'subscriptions') {
        const data = await api('/api/listening/subscriptions?page=1');
        const items = data.items || [];
        if (!items.length) { body.innerHTML = '<div class="empty-state">暂无订阅专辑</div>'; return; }
        body.innerHTML = `<div class="album-grid">${items.map((x) => albumCardHtml(x.album)).join('')}</div>`;
        bindAlbumCards(body);
      } else if (tab === 'updates') {
        const data = await api('/api/listening/updates');
        const items = data.items || [];
        if (!items.length) { body.innerHTML = '<div class="empty-state">暂无最新更新</div>'; return; }
        const tracks = items.map((x) => x.track);
        body.innerHTML = `<div class="list-col">${tracks.map((t, i) => trackRowHtml(t, i)).join('')}</div>`;
        bindTrackRows(body, tracks, null, true);
      } else if (tab === 'favorites') {
        const data = await api('/api/listening/favorites?page=1');
        const items = data.items || [];
        if (!items.length) { body.innerHTML = '<div class="empty-state">暂无收藏声音</div>'; return; }
        body.innerHTML = `<div class="list-col">${items.map((t, i) => trackRowHtml(t, i)).join('')}</div>`;
        bindTrackRows(body, items, null, true);
      }
    } catch (e) {
      body.innerHTML = `<div class="empty-state">加载失败：${esc(e.message)}</div>`;
    }
  }

  function renderBookmarks() {
    const list = state.bootstrap?.bookmarks || [];
    const body = $('#listening-body');
    if (!list.length) {
      body.innerHTML = '<div class="empty-state">暂无书签，播放时点击底部 🔖 即可记录当前位置</div>';
      return;
    }
    body.innerHTML = `<div class="list-col">${list.map((b, i) => `
      <div class="list-row" data-bidx="${i}">
        <div class="row-main">
          <div class="row-title">${esc(b.track.title)}</div>
          <div class="row-sub">${esc(b.track.album || '')} · 书签位置 ${fmtTime((b.position || 0) / 1000)}</div>
        </div>
        <button class="btn btn-danger" data-bdel="${esc(b.track.id)}">删除</button>
      </div>`).join('')}</div>`;
    body.querySelectorAll('.list-row[data-bidx]').forEach((row) => {
      row.onclick = (ev) => {
        if (ev.target.dataset.bdel) return;
        const b = list[Number(row.dataset.bidx)];
        const track = { ...b.track, number: String(b.track.id || '').split(':').pop() };
        playTrackInAlbum(track, (b.position || 0) / 1000);
      };
    });
    body.querySelectorAll('[data-bdel]').forEach((btn) => {
      btn.onclick = async (ev) => {
        ev.stopPropagation();
        const res = await api('/api/bookmarks/remove', {
          method: 'POST', body: JSON.stringify({ trackId: btn.dataset.bdel }),
        });
        state.bootstrap.bookmarks = res.bookmarks;
        renderBookmarks();
        toast('已删除书签');
      };
    });
  }

  // ----------------------------------------------------------------- Playback

  async function playFromQueue(tracks, index, startSec = 0, autoPlay = true) {
    if (!tracks || !tracks[index]) return;
    state.queue = tracks;
    state.queueIndex = index;
    state.restoredPosSec = 0;
    const track = tracks[index];
    state.currentTrack = track;
    renderQueueDrawer();
    updatePlayerMeta(track);

    try {
      state.loadingAudio = true;
      const quality = state.bootstrap?.settings?.quality || 'auto';
      const qs = new URLSearchParams({ id: track.number, quality });
      const resolved = await api(`/api/track/resolve?${qs}`);
      if (state.currentTrack?.number !== track.number) return;
      state.currentRequiresReward = !!resolved.requiresReward;
      state.playStartedAt = Date.now();
      state.lastSyncAt = Date.now();
      state.lastUsageTickAt = Date.now();

      audio.pause();
      audio.src = resolved.audioUrl;
      audio.playbackRate = state.bootstrap?.settings?.speed || 1.0;
      audio.volume = state.bootstrap?.settings?.volume ?? 1.0;

      const s = state.bootstrap?.settings || {};
      const introTarget = (startSec <= 0 && s.skipTrim && s.introSeconds > 0) ? s.introSeconds : startSec;

      audio.onloadedmetadata = () => {
        if (introTarget > 0 && Number.isFinite(audio.duration) && introTarget < audio.duration - 2) {
          audio.currentTime = introTarget;
        }
        $('#time-dur').textContent = fmtTime(audio.duration || track.duration);
        updateMediaSession(track);
      };

      if (autoPlay) {
        await audio.play();
        $('#btn-play').textContent = '⏸';
      }
      persistSession(introTarget * 1000);
    } catch (e) {
      if (e && e.name !== 'AbortError') toast(e.message);
      $('#btn-play').textContent = '▶';
    } finally {
      state.loadingAudio = false;
    }
  }

  function updatePlayerMeta(track) {
    $('#player-title').textContent = track.title || '未知声音';
    $('#player-sub').textContent = [track.album, track.artist].filter(Boolean).join(' · ') || 'XMPro';
    $('#player-cover').src = track.cover_url || '';
    document.title = `${track.title || 'XMPro'} - XMPro 桌面版`;
  }

  function updateMediaSession(track) {
    if (!('mediaSession' in navigator)) return;
    navigator.mediaSession.metadata = new MediaMetadata({
      title: track.title || '',
      artist: track.artist || '',
      album: track.album || '',
      artwork: track.cover_url ? [{ src: track.cover_url }] : [],
    });
    navigator.mediaSession.setActionHandler('play', () => audio.play());
    navigator.mediaSession.setActionHandler('pause', () => audio.pause());
    navigator.mediaSession.setActionHandler('previoustrack', () => playStep(-1));
    navigator.mediaSession.setActionHandler('nexttrack', () => playStep(1));
  }

  function playStep(delta) {
    const nextIdx = state.queueIndex + delta;
    if (nextIdx < 0 || nextIdx >= state.queue.length) {
      toast(delta > 0 ? '已经是队列最后一集' : '已经是第一集');
      return;
    }
    syncCurrentProgress();
    playFromQueue(state.queue, nextIdx, 0, true);
  }

  function renderQueueDrawer() {
    $('#queue-count').textContent = String(state.queue.length);
    $('#queue-list').innerHTML = state.queue.map((t, i) =>
      `<div class="queue-item ${i === state.queueIndex ? 'active' : ''}" data-qidx="${i}">${i + 1}. ${esc(t.title)}</div>`
    ).join('');
    $('#queue-list').querySelectorAll('.queue-item').forEach((el) => {
      el.onclick = () => playFromQueue(state.queue, Number(el.dataset.qidx), 0, true);
    });
  }

  function persistSession(posMs) {
    if (!state.currentTrack) return;
    api('/api/listening/session', {
      method: 'POST',
      body: JSON.stringify({
        track: state.currentTrack,
        queue: state.queue,
        index: state.queueIndex,
        position_ms: Math.floor(posMs || (audio.currentTime || 0) * 1000),
        quality: state.bootstrap?.settings?.quality || 'auto',
      }),
    }).catch(() => {});
  }

  function syncCurrentProgress() {
    if (!state.currentTrack || !Number.isFinite(audio.currentTime)) return;
    const now = Date.now();
    api('/api/listening/sync', {
      method: 'POST',
      body: JSON.stringify({
        track: state.currentTrack,
        positionSeconds: audio.currentTime,
        startedAtMs: state.playStartedAt || (now - 5000),
        endedAtMs: now,
      }),
    }).catch(() => {});
    persistSession(audio.currentTime * 1000);
  }

  audio.addEventListener('play', () => { $('#btn-play').textContent = '⏸'; });
  audio.addEventListener('pause', () => {
    $('#btn-play').textContent = '▶';
    syncCurrentProgress();
  });
  audio.addEventListener('ended', () => {
    syncCurrentProgress();
    if (state.sleepMode === -1) {
      state.sleepMode = 0;
      $('#sel-sleep').value = '0';
      toast('播完本集，已定时暂停');
      return;
    }
    if (state.queueIndex + 1 < state.queue.length) {
      playFromQueue(state.queue, state.queueIndex + 1, 0, true);
    }
  });
  audio.addEventListener('timeupdate', () => {
    const cur = audio.currentTime || 0;
    const dur = audio.duration || state.currentTrack?.duration || 0;
    $('#time-cur').textContent = fmtTime(cur);
    if (dur > 0) {
      $('#time-dur').textContent = fmtTime(dur);
      if (!state.seeking) $('#seek-bar').value = String(Math.floor((cur / dur) * 1000));
    }
    // Manual outro skip
    const s = state.bootstrap?.settings || {};
    if (s.skipTrim && s.outroSeconds > 0 && dur > s.outroSeconds + 5 && cur >= dur - s.outroSeconds) {
      if (state.queueIndex + 1 < state.queue.length) {
        playStep(1);
        return;
      }
    }
    // Sleep timer countdown
    if (state.sleepMode > 0 && state.sleepDeadline > 0 && Date.now() >= state.sleepDeadline) {
      state.sleepMode = 0;
      state.sleepDeadline = 0;
      $('#sel-sleep').value = '0';
      audio.pause();
      toast('定时关闭已到达，已暂停播放');
      return;
    }
    // Periodic cloud sync & usage debit tick
    const now = Date.now();
    if (!audio.paused && now - state.lastSyncAt >= 20000) {
      state.lastSyncAt = now;
      syncCurrentProgress();
    }
    if (!audio.paused && state.currentRequiresReward && now - state.lastUsageTickAt >= 15000) {
      const elapsed = (now - state.lastUsageTickAt) / 1000;
      state.lastUsageTickAt = now;
      api('/api/usage/tick', { method: 'POST', body: JSON.stringify({ seconds: elapsed }) }).catch(() => {});
    }
  });

  // ----------------------------------------------------------------- Settings

  function renderSettings() {
    const accounts = state.bootstrap?.accounts || [];
    const s = state.bootstrap?.settings || {};
    $('#settings-body').innerHTML = `
      <div class="card">
        <h3>导入账号（Cookie）</h3>
        <div class="muted">从手机端 XMPro 的「导出 Cookie」复制后粘贴到这里，即可无缝同步账号与设备听时额度。</div>
        <textarea id="cookie-input" class="input-area" placeholder="粘贴 1&_token=...; 1&_device=..."></textarea>
        <div class="form-row">
          <button class="btn btn-primary" id="btn-import-cookie">导入并登录</button>
        </div>
      </div>

      <div class="card">
        <h3>已登录账号 (${accounts.length})</h3>
        ${accounts.length ? accounts.map((a) => `
          <div class="list-row" style="cursor:default;">
            <div class="row-main">
              <div class="row-title">
                ${esc(a.nickname || `UID ${a.uid}`)}
                ${a.active ? '<span class="badge">当前</span>' : ''}
                ${a.primary ? '<span class="badge">主账号</span>' : ''}
              </div>
              <div class="row-sub">UID ${esc(a.uid)} · 设备 ${esc(a.deviceHint)} · 听时 ${fmtQuota(a.remainingSeconds)}</div>
            </div>
            ${!a.active ? `<button class="btn btn-tonal" data-act="switch" data-id="${esc(a.identity)}">切换</button>` : ''}
            <button class="btn btn-tonal" data-act="quota" data-id="${esc(a.identity)}">查听时</button>
            <button class="btn btn-tonal" data-act="claim" data-id="${esc(a.identity)}">领福利</button>
            <button class="btn btn-tonal" data-act="export" data-id="${esc(a.identity)}">复制Cookie</button>
            <button class="btn btn-danger" data-act="remove" data-id="${esc(a.identity)}">移除</button>
          </div>
        `).join('') : '<div class="muted">尚未导入账号</div>'}
        <div class="form-row">
          <label><input type="checkbox" id="chk-autoclaim" ${s.autoClaim !== false ? 'checked' : ''} /> 后台自动领取免费听时福利</label>
        </div>
      </div>

      <div class="card">
        <h3>播放与外观</h3>
        <div class="form-row">
          <label>主题</label>
          <select id="set-theme" class="input-box">
            <option value="system" ${s.themeMode === 'system' ? 'selected' : ''}>跟随系统</option>
            <option value="light" ${s.themeMode === 'light' ? 'selected' : ''}>浅色</option>
            <option value="dark" ${s.themeMode === 'dark' ? 'selected' : ''}>深色</option>
          </select>
          <label>音质</label>
          <select id="set-quality" class="input-box">
            <option value="auto" ${s.quality === 'auto' ? 'selected' : ''}>自动最高</option>
            <option value="m4a_128" ${s.quality === 'm4a_128' ? 'selected' : ''}>M4A 128k</option>
            <option value="m4a_64" ${s.quality === 'm4a_64' ? 'selected' : ''}>M4A 64k</option>
            <option value="mp3_64" ${s.quality === 'mp3_64' ? 'selected' : ''}>MP3 64k</option>
            <option value="mp3_32" ${s.quality === 'mp3_32' ? 'selected' : ''}>MP3 32k</option>
          </select>
        </div>
        <div class="form-row">
          <label><input type="checkbox" id="chk-skip" ${s.skipTrim ? 'checked' : ''} /> 启用跳过片头/片尾</label>
          <label>片头(秒)</label>
          <input id="inp-intro" class="input-box" type="number" min="0" max="180" value="${s.introSeconds ?? 15}" style="width:76px;" />
          <label>片尾(秒)</label>
          <input id="inp-outro" class="input-box" type="number" min="0" max="180" value="${s.outroSeconds ?? 15}" style="width:76px;" />
          <button class="btn btn-primary" id="btn-save-settings">保存设置</button>
        </div>
      </div>

      <div class="card">
        <h3>备份与恢复（与手机端 XMPro 互通）</h3>
        <div class="muted">导出的 JSON 备份与安卓版 XMPro 完全兼容，可在手机和电脑间互导书单、书签与登录态。</div>
        <div class="form-row">
          <button class="btn btn-tonal" id="btn-export-full">导出备份（含登录信息）</button>
          <button class="btn btn-tonal" id="btn-export-lite">导出备份（不含登录）</button>
          <label class="btn btn-primary" style="cursor:pointer;">
            导入备份文件
            <input id="file-import-backup" type="file" accept=".json" style="display:none;" />
          </label>
        </div>
      </div>
    `;

    $('#btn-import-cookie').onclick = async () => {
      const cookie = $('#cookie-input').value.trim();
      if (!cookie) return toast('请粘贴 Cookie');
      try {
        await api('/api/accounts/import', { method: 'POST', body: JSON.stringify({ cookie, makePrimary: true }) });
        await refreshBootstrap();
        renderSettings();
        toast('账号导入成功');
      } catch (e) { toast(e.message); }
    };

    $('#settings-body').querySelectorAll('[data-act]').forEach((btn) => {
      btn.onclick = async () => {
        const id = btn.dataset.id;
        const act = btn.dataset.act;
        try {
          if (act === 'switch') {
            state.bootstrap = await api('/api/accounts/switch', { method: 'POST', body: JSON.stringify({ identity: id }) });
            toast('已切换账号');
          } else if (act === 'quota') {
            const res = await api('/api/accounts/quota', { method: 'POST', body: JSON.stringify({ identity: id }) });
            state.bootstrap.accounts = res.accounts;
            toast(`当前可用听时：${fmtQuota(res.quota.remainingSeconds)}`);
          } else if (act === 'claim') {
            const res = await api('/api/accounts/claim', { method: 'POST', body: JSON.stringify({ identity: id }) });
            state.bootstrap.accounts = res.accounts;
            toast(`领取成功，当前听时：${fmtQuota(res.quota.remainingSeconds)}`);
          } else if (act === 'export') {
            const res = await api(`/api/accounts/export-cookie?identity=${encodeURIComponent(id)}`);
            await navigator.clipboard.writeText(res.cookie);
            toast('已复制 Cookie 到剪贴板');
          } else if (act === 'remove') {
            state.bootstrap = await api('/api/accounts/remove', { method: 'POST', body: JSON.stringify({ identity: id }) });
            toast('已移除账号');
          }
          updateAccountPill();
          renderSettings();
        } catch (e) { toast(e.message); }
      };
    });

    $('#chk-autoclaim').onchange = async (ev) => {
      const res = await api('/api/settings', { method: 'POST', body: JSON.stringify({ autoClaim: ev.target.checked }) });
      state.bootstrap.settings = res.settings;
      toast(ev.target.checked ? '已开启自动领取福利' : '已关闭自动领取福利');
    };

    $('#btn-save-settings').onclick = async () => {
      const payload = {
        themeMode: $('#set-theme').value,
        quality: $('#set-quality').value,
        skipTrim: $('#chk-skip').checked,
        introSeconds: Number($('#inp-intro').value) || 0,
        outroSeconds: Number($('#inp-outro').value) || 0,
      };
      const res = await api('/api/settings', { method: 'POST', body: JSON.stringify(payload) });
      state.bootstrap.settings = res.settings;
      applyTheme(res.settings.themeMode);
      toast('设置已保存');
    };

    $('#btn-export-full').onclick = () => { window.location.href = '/api/backup/export?includeCredentials=true'; };
    $('#btn-export-lite').onclick = () => { window.location.href = '/api/backup/export?includeCredentials=false'; };
    $('#file-import-backup').onchange = async (ev) => {
      const file = ev.target.files?.[0];
      if (!file) return;
      try {
        const text = await file.text();
        const res = await api('/api/backup/import', { method: 'POST', body: text, rawBody: true });
        state.bootstrap = res.bootstrap;
        applyTheme(state.bootstrap.settings.themeMode);
        updateAccountPill();
        renderSettings();
        toast(`备份导入完成（恢复 ${res.result.accounts} 个账号）`);
      } catch (e) { toast(e.message); }
    };
  }

  // ---------------------------------------------------------------- Bootstrap

  async function refreshBootstrap() {
    state.bootstrap = await api('/api/bootstrap');
    const s = state.bootstrap.settings || {};
    applyTheme(s.themeMode || 'system');
    $('#sel-speed').value = String(s.speed || 1);
    $('#vol-bar').value = String(Math.round((s.volume ?? 1) * 100));
    audio.volume = s.volume ?? 1;
    audio.playbackRate = s.speed || 1;
    updateAccountPill();
  }

  function bindGlobalEvents() {
    $$('.nav-item').forEach((btn) => { btn.onclick = () => switchView(btn.dataset.view); });
    $('#account-pill').onclick = () => switchView('settings');
    $('#btn-refresh-home').onclick = () => loadChannels();
    $('#btn-search').onclick = () => doSearch(1);
    $('#search-input').addEventListener('keydown', (e) => { if (e.key === 'Enter') doSearch(1); });
    $$('.seg-btn').forEach((b) => {
      b.onclick = () => {
        state.searchKind = b.dataset.kind;
        $$('.seg-btn').forEach((x) => x.classList.toggle('active', x === b));
        if (state.searchQuery) doSearch(1);
      };
    });
    $$('#listening-tabs .chip').forEach((c) => { c.onclick = () => loadListeningTab(c.dataset.tab); });
    $('#btn-refresh-history').onclick = () => loadHistoryView();
    $('#btn-refresh-listening').onclick = () => loadListeningTab(state.listeningTab);
    $('#btn-album-back').onclick = () => switchView(state.prevView || 'discover');
    $('#btn-album-order').onclick = () => {
      state.albumAsc = !state.albumAsc;
      if (state.album) openAlbum(state.album.album.id, 1);
    };
    $('#btn-album-sub').onclick = async () => {
      if (!state.album) return;
      try {
        state.albumSubscribed = !state.albumSubscribed;
        await api('/api/listening/subscribe', {
          method: 'POST',
          body: JSON.stringify({ albumId: state.album.album.id, subscribed: state.albumSubscribed }),
        });
        $('#btn-album-sub').textContent = state.albumSubscribed ? '已订阅' : '订阅';
        toast(state.albumSubscribed ? '已订阅专辑' : '已取消订阅');
      } catch (e) { toast(e.message); }
    };

    // Player controls
    $('.player-meta').style.cursor = 'pointer';
    $('.player-meta').title = '点击查看所属专辑并定位到当前集';
    $('.player-meta').onclick = () => {
      openAlbumAtCurrentTrack();
    };
    $('#btn-play').onclick = () => {
      if (!state.currentTrack) return toast('请先选择要播放的声音');
      if (state.loadingAudio) return;
      if (!audio.getAttribute('src')) {
        playFromQueue(state.queue, state.queueIndex, state.restoredPosSec || 0, true);
        return;
      }
      if (audio.paused) audio.play().catch((e) => { if (e && e.name !== 'AbortError') toast(e.message); });
      else audio.pause();
    };
    $('#btn-prev').onclick = () => playStep(-1);
    $('#btn-next').onclick = () => playStep(1);
    document.addEventListener('keydown', (e) => {
      const tag = (e.target && e.target.tagName) ? e.target.tagName.toUpperCase() : '';
      if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || e.target?.isContentEditable) return;
      if (e.key === 'ArrowLeft') {
        if (!state.currentTrack || !audio.getAttribute('src')) return;
        e.preventDefault();
        audio.currentTime = Math.max(0, (audio.currentTime || 0) - 15);
      } else if (e.key === 'ArrowRight') {
        if (!state.currentTrack || !audio.getAttribute('src')) return;
        e.preventDefault();
        audio.currentTime = Math.min(audio.duration || 1e9, (audio.currentTime || 0) + 15);
      } else if (e.key === ' ' && tag !== 'BUTTON') {
        if (!state.currentTrack) return;
        e.preventDefault();
        $('#btn-play').click();
      }
    });
    $('#seek-bar').addEventListener('input', () => { state.seeking = true; });
    $('#seek-bar').addEventListener('change', (e) => {
      state.seeking = false;
      const dur = audio.duration || state.currentTrack?.duration || 0;
      if (dur > 0) audio.currentTime = (Number(e.target.value) / 1000) * dur;
    });
    $('#sel-speed').onchange = async (e) => {
      const speed = Number(e.target.value) || 1;
      audio.playbackRate = speed;
      const res = await api('/api/settings', { method: 'POST', body: JSON.stringify({ speed }) });
      state.bootstrap.settings = res.settings;
    };
    $('#sel-sleep').onchange = (e) => {
      const val = Number(e.target.value);
      state.sleepMode = val;
      state.sleepDeadline = val > 0 ? Date.now() + val * 60 * 1000 : 0;
      toast(val === 0 ? '已关闭定时' : val === -1 ? '将在本集播完后暂停' : `将在 ${val} 分钟后暂停`);
    };
    $('#vol-bar').oninput = (e) => { audio.volume = Number(e.target.value) / 100; };
    $('#vol-bar').onchange = async (e) => {
      const volume = Number(e.target.value) / 100;
      const res = await api('/api/settings', { method: 'POST', body: JSON.stringify({ volume }) });
      state.bootstrap.settings = res.settings;
    };
    $('#btn-bookmark').onclick = async () => {
      if (!state.currentTrack) return toast('当前没有在播放声音');
      try {
        const res = await api('/api/bookmarks/add', {
          method: 'POST',
          body: JSON.stringify({ track: state.currentTrack, positionMs: Math.floor((audio.currentTime || 0) * 1000) }),
        });
        state.bootstrap.bookmarks = res.bookmarks;
        toast(`已添加书签 (${fmtTime(audio.currentTime)})`);
      } catch (e) { toast(e.message); }
    };
    $('#btn-fav').onclick = async () => {
      if (!state.currentTrack) return toast('当前没有在播放声音');
      try {
        await api('/api/listening/favorite', {
          method: 'POST',
          body: JSON.stringify({ track: state.currentTrack, favorite: true }),
        });
        $('#btn-fav').textContent = '♥';
        toast('已收藏当前声音');
      } catch (e) { toast(e.message); }
    };
    $('#btn-queue').onclick = () => {
      const drawer = $('#queue-drawer');
      drawer.classList.toggle('hidden');
      if (!drawer.classList.contains('hidden')) {
        const active = $('#queue-list .queue-item.active');
        if (active) requestAnimationFrame(() => active.scrollIntoView({ block: 'center' }));
      }
    };
    $('#btn-close-queue').onclick = () => $('#queue-drawer').classList.add('hidden');
    $('#btn-shutdown-app').onclick = async () => {
      if (!confirm('确定要彻底关闭 XMPro 本地服务吗？')) return;
      await api('/api/shutdown', { method: 'POST' }).catch(() => {});
      toast('服务已关闭，可以关闭本窗口');
      setTimeout(() => window.close(), 300);
    };
  }

  async function init() {
    bindGlobalEvents();
    await refreshBootstrap();
    const sess = state.bootstrap?.playSession;
    if (sess && sess.track && Array.isArray(sess.queue) && sess.queue.length) {
      state.queue = sess.queue;
      state.queueIndex = Math.min(Math.max(sess.index || 0, 0), sess.queue.length - 1);
      state.currentTrack = sess.track;
      updatePlayerMeta(sess.track);
      renderQueueDrawer();
      const posSec = (sess.position_ms || 0) / 1000;
      state.restoredPosSec = posSec;
      $('#time-cur').textContent = fmtTime(posSec);
      const dur = sess.track.duration || 0;
      if (dur > 0) {
        $('#time-dur').textContent = fmtTime(dur);
        $('#seek-bar').value = String(Math.min(1000, Math.floor((posSec / dur) * 1000)));
      }
    }
    loadChannels();
  }

  init().catch((e) => toast(`初始化失败：${e.message}`));
})();
