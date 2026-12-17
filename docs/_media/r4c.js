/*
 * resilience4cata.dev: theme behaviour for Docsify 4 (no build step).
 *
 * - header: language switcher (same page in another language: en, es, pt, zh), theme toggle (system → light → dark),
 *   search box moved from the sidebar into the header, mobile menu
 * - GitHub alerts  > [!NOTE] / [!TIP] / [!IMPORTANT] / [!WARNING] / [!CAUTION] / [!MEASURED]
 * - <!-- compare:start --> … <!-- compare:end -->: "You write / The processor writes" panes
 * - <div class="r4c-facts"> + one-row table: the spec strip of policy pages
 * - Mermaid fences, themed from the CSS tokens, re-rendered when the theme changes
 * - breadcrumbs, policy icon in the title, lede, right-hand "On this page", prev/next, "Edit this page"
 * - landing pages (/en/, /es/, /pt/, /zh/): no sidebar, full width, the breaker board (switches that rewrite the
 *   generated class, COMPOSE) and install tabs
 */
(function () {
  'use strict';

  var REPO = 'fabiangftech/resilience4cata';
  var BRANCH = 'main';
  var POLICIES = ['retry', 'hedge', 'circuit-breaker', 'rate-limiter', 'adaptive-limit', 'timeout', 'bulkhead', 'fallback'];

  var I18N = {
    en: {
      note: 'Note', tip: 'Tip', important: 'Important', warning: 'Warning', caution: 'Caution', measured: 'Measured',
      youWrite: 'You write', processorWrites: 'The processor writes', abridged: 'generated, abridged', generated: 'generated',
      onThisPage: 'On this page', previous: 'Previous', next: 'Next', docs: 'Docs',
      edit: 'Edit this page on GitHub', otherLang: 'Leer en español',
      system: 'System', light: 'Light', dark: 'Dark', themeLabel: 'Color theme: ',
      nav: { learn: 'Learn', policies: 'Policies', frameworks: 'Frameworks', reference: 'Reference', project: 'Project' },
      framework: 'Framework',
      menu: 'Navigation', language: 'Language', skip: 'Skip to content', copy: 'Copy', copied: 'Copied', searchFor: 'Search for', stack: 'Nesting order', method: 'method'
    },
    es: {
      note: 'Nota', tip: 'Consejo', important: 'Importante', warning: 'Advertencia', caution: 'Precaución', measured: 'Medido',
      youWrite: 'Tú escribes', processorWrites: 'El procesador escribe', abridged: 'generado, abreviado', generated: 'generado',
      onThisPage: 'En esta página', previous: 'Anterior', next: 'Siguiente', docs: 'Docs',
      edit: 'Editar esta página en GitHub', otherLang: 'Read in English',
      system: 'Sistema', light: 'Claro', dark: 'Oscuro', themeLabel: 'Tema de color: ',
      nav: { learn: 'Aprender', policies: 'Políticas', frameworks: 'Frameworks', reference: 'Referencia', project: 'Proyecto' },
      framework: 'Framework',
      menu: 'Navegación', language: 'Idioma', skip: 'Saltar al contenido', copy: 'Copiar', copied: 'Copiado', searchFor: 'Buscar', stack: 'Orden de anidación', method: 'método'
    },
    pt: {
      note: 'Nota', tip: 'Dica', important: 'Importante', warning: 'Atenção', caution: 'Cuidado', measured: 'Medido',
      youWrite: 'Você escreve', processorWrites: 'O processador escreve', abridged: 'gerado, resumido', generated: 'gerado',
      onThisPage: 'Nesta página', previous: 'Anterior', next: 'Próxima', docs: 'Docs',
      edit: 'Editar esta página no GitHub', otherLang: 'Read in English',
      system: 'Sistema', light: 'Claro', dark: 'Escuro', themeLabel: 'Tema de cores: ',
      nav: { learn: 'Aprender', policies: 'Políticas', frameworks: 'Frameworks', reference: 'Referência', project: 'Projeto' },
      framework: 'Framework',
      menu: 'Navegação', language: 'Idioma', skip: 'Pular para o conteúdo', copy: 'Copiar', copied: 'Copiado', searchFor: 'Buscar', stack: 'Ordem de aninhamento', method: 'método'
    },
    zh: {
      note: '注意', tip: '提示', important: '重要', warning: '警告', caution: '小心', measured: '实测',
      youWrite: '你写的代码', processorWrites: '处理器生成的代码', abridged: '生成，已节选', generated: '生成',
      onThisPage: '本页内容', previous: '上一页', next: '下一页', docs: '文档',
      edit: '在 GitHub 上编辑此页', otherLang: 'Read in English',
      system: '跟随系统', light: '浅色', dark: '深色', themeLabel: '颜色主题：',
      nav: { learn: '学习', policies: '策略', frameworks: '框架', reference: '参考', project: '项目' },
      framework: '框架',
      menu: '导航', language: '语言', skip: '跳到正文', copy: '复制', copied: '已复制', searchFor: '搜索', stack: '嵌套顺序', method: '方法'
    }
  };
  var LANGS = ['en', 'es', 'pt', 'zh'];
  var LANG_TAG = { en: 'en', es: 'es', pt: 'pt-BR', zh: 'zh-CN' };
  var LANG_CODE = { en: 'EN', es: 'ES', pt: 'PT', zh: '中文' };
  var LANG_NAME = { en: 'English', es: 'Español', pt: 'Português', zh: '简体中文' };
  var LANDING_TITLE = {
    en: 'resilience4cata: resilience, compiled',
    es: 'resilience4cata: resiliencia, compilada',
    pt: 'resilience4cata: resiliência, compilada',
    zh: 'resilience4cata：编译期生成的弹性'
  };
  var LANG_PREFIX = /^\/(en|es|pt|zh)\//;

  // The header's sections. Each one shows only its own groups of the sidebar (the groups of _sidebar.md, matched by
  // their first link), so the tree beside a page is the part of the site the page belongs to.
  var SECTIONS = ['learn', 'policies', 'frameworks', 'reference', 'project'];
  var SECTION_HOME = { learn: 'start/installation', policies: 'policies/', frameworks: 'guides/spring',
    reference: 'reference/configuration', project: 'performance' };
  function sectionOfHref(h) {
    var p = hrefPath(h || '');
    if (/^\/(en|es|pt|zh)\/$/.test(p)) return 'langs';
    if (/\/guides\/(spring|micronaut|quarkus)(-[a-z]+)?$/.test(p)) return 'frameworks';
    if (/\/(start|migrate|guides)\//.test(p)) return 'learn';
    if (/\/policies\//.test(p)) return 'policies';
    if (/\/reference\/|\/errors$|\/changelog$|\/faq$|javadoc\.io/.test(p)) return 'reference';
    return 'project';
  }

  // The framework guides: an overview (install, cost, limits) and the same five pages for each framework.
  var FRAMEWORKS = { spring: 'Spring Boot', micronaut: 'Micronaut', quarkus: 'Quarkus' };
  var FRAMEWORK_PATH = /^\/(en|es|pt|zh)\/guides\/(spring|micronaut|quarkus)(?:-([a-z]+))?$/;
  // Until 1.4.0 each framework guide was one page; links to its sections (such as the Dev UI's in Quarkus 1.3.0,
  // /en/guides/quarkus#dev-ui) go to the page the section moved to.
  var MOVED_IDS = (function () {
    var common = { policies: 'features feature-retry feature-circuit-breaker feature-rate-limiter feature-bulkhead ' +
        'feature-adaptive-limit feature-timeout feature-hedge feature-fallback feature-combining feature-pipeline ' +
        'feature-rejections', configuration: 'configuration beans switches' };
    var pages = {
      spring: { beans: 'classes interfaces http-service-clients openfeign reactive', observability: 'actuator events opentelemetry', testing: 'testing aot' },
      micronaut: { beans: 'classes interfaces declarative-clients reactive', observability: 'management events opentelemetry', testing: 'testing native' },
      quarkus: { beans: 'classes interfaces rest-client reactive', observability: 'observability dev-ui', testing: 'testing native' }
    };
    var out = {};
    Object.keys(pages).forEach(function (fw) {
      out[fw] = {};
      [pages[fw], common].forEach(function (byPage) {
        Object.keys(byPage).forEach(function (page) {
          byPage[page].split(' ').forEach(function (id) { out[fw][id] = page; });
        });
      });
    });
    return out;
  })();
  /** Where a link to a section of an old one-page framework guide goes now, or null. */
  function movedSection(path, search, hash) {
    var m = FRAMEWORK_PATH.exec(path.replace(/\.md$/, ''));
    if (!m || m[3]) return null;
    var id = (/[?&]id=([\w-]+)/.exec(search) || [])[1] || hash.replace(/^#/, '');
    var to = id && MOVED_IDS[m[2]][id];
    return to ? '/' + m[1] + '/guides/' + m[2] + '-' + to + '?id=' + id : null;
  }
  // Before Docsify starts, which would otherwise take the old link's #id for a route.
  var movedTo = movedSection(location.pathname, location.search, location.hash);
  if (movedTo) location.replace(movedTo);
  /** The site language for a stored choice or a browser language tag (es-AR → es, pt-PT → pt, zh-TW → zh). */
  function siteLang(tag) {
    var m = /^(en|es|pt|zh)\b/i.exec(tag || '');
    return m ? m[1].toLowerCase() : 'en';
  }

  var CALLOUT_ICONS = {
    note: '<circle cx="12" cy="12" r="9"/><path d="M12 11v6"/><circle cx="12" cy="7.5" r="0.6" fill="currentColor"/>',
    tip: '<path d="M9 18h6"/><path d="M10 21h4"/><path d="M12 3a6 6 0 0 0-3.6 10.8c.6.5 1 1.2 1.1 2h5c.1-.8.5-1.5 1.1-2A6 6 0 0 0 12 3z"/>',
    important: '<path d="M4 4h16v12H8l-4 4z"/><path d="M12 7v4"/><circle cx="12" cy="13.5" r="0.6" fill="currentColor"/>',
    warning: '<path d="M12 3 2 20h20z"/><path d="M12 10v4"/><circle cx="12" cy="17" r="0.6" fill="currentColor"/>',
    caution: '<path d="M8 3h8l5 5v8l-5 5H8l-5-5V8z"/><path d="M12 8v5"/><circle cx="12" cy="16" r="0.6" fill="currentColor"/>',
    measured: '<path d="M4 20h16"/><path d="M7 16v-5"/><path d="M12 16V6"/><path d="M17 16v-8"/>'
  };

  function svg(paths, cls) {
    return '<svg class="' + (cls || '') + '" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" ' +
      'stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">' + paths + '</svg>';
  }

  var store = {
    get: function (k) { try { return localStorage.getItem(k); } catch (e) { return null; } },
    set: function (k, v) { try { if (v) localStorage.setItem(k, v); else localStorage.removeItem(k); } catch (e) { /* private mode */ } }
  };
  var session = {
    get: function (k) { try { return sessionStorage.getItem(k); } catch (e) { return null; } },
    set: function (k, v) { try { sessionStorage.setItem(k, v); } catch (e) { /* private mode */ } }
  };

  function langOf(path) { var m = /^\/(es|pt|zh)(\/|$)/.exec(path || ''); return m ? m[1] : 'en'; }
  function isLanding(path) { return path === '/' || LANGS.some(function (l) { return path === '/' + l + '/'; }); }
  function escapeHtml(s) {
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }
  function $(sel, root) { return (root || document).querySelector(sel); }
  function $$(sel, root) { return Array.prototype.slice.call((root || document).querySelectorAll(sel)); }

  var current = { path: '/', lang: 'en' };

  // ---------------------------------------------------------------- tabs: persist the choice across visits
  // docsify-tabs keeps the synced label in sessionStorage; copy it to localStorage so it survives the session.
  var TAB_KEY = 'docsify-tabs.sync';
  if (!session.get(TAB_KEY) && store.get('r4c-tabs')) session.set(TAB_KEY, store.get('r4c-tabs'));
  document.addEventListener('click', function (e) {
    var t = e.target.closest && e.target.closest('.docsify-tabs__tab, .r4c-install [role="tab"]');
    if (!t) return;
    setTimeout(function () { var v = session.get(TAB_KEY); if (v) store.set('r4c-tabs', v); }, 0);
  });
  function rememberTab(label) {
    var list = [];
    try { list = JSON.parse(session.get(TAB_KEY)) || []; } catch (e) { list = []; }
    list = [label].concat(list.filter(function (l) { return l !== label; }));
    session.set(TAB_KEY, JSON.stringify(list));
    store.set('r4c-tabs', JSON.stringify(list));
  }
  function preferredTab(labels) {
    var list = [];
    try { list = JSON.parse(session.get(TAB_KEY)) || []; } catch (e) { list = []; }
    for (var i = 0; i < list.length; i++) if (labels.indexOf(list[i]) >= 0) return list[i];
    return null;
  }

  // ---------------------------------------------------------------- theme
  var root = document.documentElement;
  var darkQuery = window.matchMedia ? matchMedia('(prefers-color-scheme: dark)') : null;
  function themeMode() { return root.getAttribute('data-theme') || 'system'; }
  function updateThemeButton() {
    var b = $('.r4c-theme');
    if (!b) return;
    var L = I18N[current.lang];
    b.querySelector('span').textContent = L[themeMode()];
    b.setAttribute('aria-label', L.themeLabel + L[themeMode()]);
    b.setAttribute('title', L.themeLabel + L[themeMode()]);
  }
  function cycleTheme() {
    var next = { system: 'light', light: 'dark', dark: 'system' }[themeMode()];
    if (next === 'system') root.removeAttribute('data-theme'); else root.setAttribute('data-theme', next);
    store.set('r4c-theme', next === 'system' ? null : next);
    updateThemeButton();
    renderMermaid();
  }
  if (darkQuery) {
    var onScheme = function () { if (themeMode() === 'system') renderMermaid(); };
    if (darkQuery.addEventListener) darkQuery.addEventListener('change', onScheme); else darkQuery.addListener(onScheme);
  }

  // ---------------------------------------------------------------- mermaid
  var mermaidSeq = 0;
  var mermaidRun = 0;
  function token(name) { return getComputedStyle(root).getPropertyValue('--' + name).trim(); }
  function mermaidBlock(code) {
    return '<div class="r4c-mermaid" data-src="' + encodeURIComponent(code) + '"><pre class="r4c-mermaid-src">' +
      escapeHtml(code) + '</pre></div>';
  }
  function withStateClasses(src) {
    // `:::closed`, `:::open`, `:::half` (or `class X closed`) get the state colours without a classDef in the page.
    var used = {};
    src.replace(/(?::::|\bclass\s+[^\n]*?\s)(closed|open|half|signal)\b/g, function (_, c) { used[c] = true; });
    var defs = [];
    Object.keys(used).forEach(function (c) {
      if (new RegExp('classDef\\s+' + c + '\\b').test(src)) return;
      var stroke = c === 'signal' ? token('link-line') : token(c);
      var fill = token(c + '-soft');
      defs.push('    classDef ' + c + ' fill:' + fill + ',stroke:' + stroke + ',color:' + token('ink'));
    });
    if (!defs.length) return src;
    var lines = src.split('\n');
    var i = 0;
    while (i < lines.length && (!lines[i].trim() || /^\s*%%/.test(lines[i]))) i++;
    lines.splice(i + 1, 0, defs.join('\n'));
    return lines.join('\n');
  }
  function mermaidConfig() {
    var t = {
      bg: token('bg'), surface: token('surface'), surface2: token('surface-2'), rule: token('rule'),
      ruleStrong: token('rule-strong'), ink: token('ink'), ink2: token('ink-2'), signal: token('signal'),
      signalSoft: token('signal-soft'), linkLine: token('link-line')
    };
    var dark = themeMode() === 'dark' || (themeMode() === 'system' && darkQuery && darkQuery.matches);
    return {
      startOnLoad: false,
      securityLevel: 'strict',
      theme: 'base',
      fontFamily: '"IBM Plex Sans", system-ui, sans-serif',
      flowchart: { curve: 'basis', htmlLabels: true, padding: 12, nodeSpacing: 36, rankSpacing: 40 },
      themeVariables: {
        darkMode: dark,
        fontFamily: '"IBM Plex Sans", system-ui, sans-serif',
        fontSize: '14px',
        background: t.surface,
        primaryColor: t.surface2, primaryTextColor: t.ink, primaryBorderColor: t.ruleStrong,
        secondaryColor: t.signalSoft, secondaryTextColor: t.ink, secondaryBorderColor: t.linkLine,
        tertiaryColor: t.surface, tertiaryTextColor: t.ink, tertiaryBorderColor: t.rule,
        mainBkg: t.surface2, nodeBorder: t.ruleStrong, nodeTextColor: t.ink, textColor: t.ink, titleColor: t.ink,
        lineColor: t.ink2, edgeLabelBackground: t.surface, clusterBkg: t.bg, clusterBorder: t.rule,
        noteBkgColor: t.signalSoft, noteTextColor: t.ink, noteBorderColor: t.linkLine,
        labelBackgroundColor: t.surface, stateLabelColor: t.ink, stateBkg: t.surface2, transitionColor: t.ink2,
        transitionLabelColor: t.ink2, compositeBackground: t.bg, altBackground: t.bg, specialStateColor: t.ink2,
        innerEndBackground: t.ink,
        actorBkg: t.surface2, actorBorder: t.ruleStrong, actorTextColor: t.ink, actorLineColor: t.ruleStrong,
        signalColor: t.ink2, signalTextColor: t.ink, labelBoxBkgColor: t.surface2, labelBoxBorderColor: t.ruleStrong,
        labelTextColor: t.ink, loopTextColor: t.ink, activationBkgColor: t.signalSoft, activationBorderColor: t.linkLine,
        sequenceNumberColor: t.bg
      }
    };
  }
  function renderMermaid() {
    var els = $$('.r4c-mermaid');
    if (!els.length || !window.mermaid) return;
    var run = ++mermaidRun;
    var fonts = document.fonts && document.fonts.ready ? document.fonts.ready : Promise.resolve();
    fonts.then(function () {
      if (run !== mermaidRun) return;
      window.mermaid.initialize(mermaidConfig());
      var chain = Promise.resolve();
      els.forEach(function (el) {
        chain = chain.then(function () {
          if (run !== mermaidRun || !el.isConnected) return;
          var id = 'r4c-mmd-' + (++mermaidSeq);
          return window.mermaid.render(id, withStateClasses(decodeURIComponent(el.getAttribute('data-src'))))
            .then(function (out) {
              el.innerHTML = out.svg;
              el.classList.add('is-rendered');
              el.classList.remove('is-error');
            })
            .catch(function (err) {
              var stray = document.getElementById('d' + id);
              if (stray) stray.remove();
              el.classList.add('is-error');
              if (window.console) console.warn('Mermaid:', err);
            });
        });
      });
    });
  }

  // ---------------------------------------------------------------- page components
  function callouts(article, L) {
    $$('blockquote', article).forEach(function (bq) {
      var p = bq.firstElementChild;
      if (!p || p.tagName !== 'P') return;
      var m = /^\s*\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION|MEASURED)\]/i.exec(p.textContent);
      if (!m) return;
      var first = p.firstChild;
      if (first && first.nodeType === 3) first.textContent = first.textContent.replace(/^\s*\[![A-Za-z]+\]\s*/, '');
      while (p.firstChild && (p.firstChild.nodeName === 'BR' || (p.firstChild.nodeType === 3 && !p.firstChild.textContent.trim()))) {
        p.removeChild(p.firstChild);
      }
      if (!p.childNodes.length) p.remove();
      var kind = m[1].toLowerCase();
      var box = document.createElement('div');
      box.className = 'r4c-callout r4c-callout--' + kind;
      box.setAttribute('role', 'note');
      box.innerHTML = svg(CALLOUT_ICONS[kind], 'r4c-callout__icon') +
        '<div class="r4c-callout__body"><p class="r4c-callout__title">' + L[kind] + '</p></div>';
      var body = box.lastChild;
      while (bq.firstChild) body.appendChild(bq.firstChild);
      bq.parentNode.replaceChild(box, bq);
    });
  }

  function compareBlocks(html, L) {
    return html.replace(/<!--\s*compare:start\s*-->([\s\S]*?)<!--\s*compare:end\s*-->/g, function (all, inner) {
      var pres = inner.match(/<pre[\s>][\s\S]*?<\/pre>/g) || [];
      if (pres.length < 2) return inner;
      var abridged = /not-compiled:[^>]*abridged/i.test(inner);
      return '<div class="r4c-compare-wrap"><div class="r4c-compare">' +
        '<div class="r4c-compare__pane r4c-compare__src"><div class="r4c-compare__label"><b>' + L.youWrite + '</b></div>' + pres[0] + '</div>' +
        '<div class="r4c-compare__pane r4c-compare__gen"><div class="r4c-compare__label"><b>' + L.processorWrites + '</b><span>' +
        (abridged ? L.abridged : L.generated) + '</span></div>' + pres[1] + '</div>' +
        '</div></div>';
    });
  }

  function factsStrips(article) {
    $$('.r4c-facts', article).forEach(function (box) {
      var table = $('table', box);
      if (!table) return;
      var heads = $$('thead th', table);
      var rows = $$('tbody tr', table);
      if (rows.length !== 1) { box.classList.add('r4c-facts--table'); return; }
      var cells = $$('td', rows[0]);
      var dl = document.createElement('dl');
      dl.className = 'r4c-spec';
      heads.forEach(function (th, i) {
        var d = document.createElement('div');
        d.innerHTML = '<dt>' + th.innerHTML + '</dt><dd>' + (cells[i] ? cells[i].innerHTML : '') + '</dd>';
        dl.appendChild(d);
      });
      dl.style.setProperty('--cols', String(Math.min(heads.length, 4)));
      box.replaceChild(dl, table.closest('.r4c-table') || table);
    });
  }

  function wrapTables(article) {
    $$('table', article).forEach(function (t) {
      if (t.parentNode.classList.contains('r4c-table') || t.closest('.r4c-home')) return;
      var w = document.createElement('div');
      w.className = 'r4c-table';
      t.parentNode.insertBefore(w, t);
      w.appendChild(t);
      breakableCode(t);
    });
  }

  // A long identifier in a table cell may wrap after a dot or before a capital letter, never inside a word
  // (CallNotPermitted|Exception, configs.external.|timeout.value); the CSS turns off breaking anywhere else.
  function breakableCode(table) {
    $$('code', table).forEach(function (c) {
      if (c.children.length || c.textContent.length < 12) return;
      var parts = c.textContent.split(/(?<=[.=,])|(?<=[a-z0-9])(?=[A-Z])/);
      if (parts.length < 2) return;
      c.textContent = '';
      parts.forEach(function (t, i) {
        if (i) c.appendChild(document.createElement('wbr'));
        c.appendChild(document.createTextNode(t));
      });
    });
  }

  function sidebarLinks() {
    return $$('.sidebar-nav a').filter(function (a) {
      var h = a.getAttribute('href') || '';
      return LANG_PREFIX.test(h);
    });
  }
  function hrefPath(h) { return (h || '').replace(/\?.*$/, ''); }
  function samePath(a, b) {
    var n = function (p) { return p.replace(/\.md$/, '').replace(/\/README$/, '/').replace(/\/$/, '/'); };
    return n(a) === n(b);
  }
  function groupOf(a) {
    var li = a.closest('.sidebar-nav > ul > li');
    if (!li) return null;
    var s = li.firstElementChild;
    if (s && (s.tagName === 'STRONG' || s.tagName === 'P')) return s.textContent.trim();
    return null;
  }

  // Docsify's search shows the raw markdown around a match. Show it as text, with the words searched for
  // highlighted again, and say which page each result is on: several pages share a heading such as "Circuit breaker".
  function plainExcerpt(text) {
    return text
      .replace(/<!--[\s\S]*?-->/g, ' ').replace(/^[^<]*?-->/, ' ').replace(/<!--[\s\S]*$/, ' ')
      .replace(/<[^>]+>/g, ' ')
      .replace(/!?\[([^\]]*)\]\([^)]*\)?/g, '$1')
      .replace(/^[^\s\[]*\.md\)?[,;:]?/, '').replace(/\]\([^)\s]*\)?/g, '').replace(/\(\.{0,2}\/[^)\s]*\)?/g, '')
      .replace(/\s*\|\s*(?:-{3,}\s*\|\s*)*/g, ' · ').replace(/:-{3,}:?|-{3,}/g, '')
      .replace(/:id=\S+/g, '').replace(/[`*_]{1,3}|^#+\s|\[|\]/g, '')
      .replace(/\s+/g, ' ').replace(/(\s·)+\s*$/, '').trim();
  }
  function pageLabel(href) {
    var path = hrefPath(href);
    var link = sidebarLinks().filter(function (a) { return samePath(hrefPath(a.getAttribute('href')), path); })[0];
    if (!link) return '';
    var parentLi = link.closest('li') && link.closest('li').parentNode.closest('li');
    var parent = parentLi && parentLi.parentNode.closest('li') ? $('a', parentLi) : null;
    var group = groupOf(link);
    return [parent ? parent.textContent.trim() : group, link.textContent.trim()].filter(Boolean).join(' › ');
  }
  function polishResults(panel, query) {
    var words = query.trim().split(/\s+/).filter(function (w) { return w.length > 1; })
      .map(function (w) { return w.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'); });
    var mark = words.length ? new RegExp('(' + words.join('|') + ')', 'gi') : null;
    $$('.matching-post', panel).forEach(function (post) {
      if (post.getAttribute('data-r4c')) return;
      post.setAttribute('data-r4c', '1');
      var a = $('a', post), p = $('p', post), h = $('h2', post);
      if (p) {
        var text = escapeHtml(plainExcerpt(p.textContent));
        p.innerHTML = mark ? text.replace(mark, '<em class="search-keyword">$1</em>') : text;
      }
      var where = a && pageLabel(a.getAttribute('href'));
      if (where && h) {
        var small = document.createElement('span');
        small.className = 'r4c-hit-where';
        small.textContent = where;
        h.parentNode.insertBefore(small, h);
      }
    });
  }

  function searchButton(article, path, L) {
    var button = $('.r4c-404-search', article);
    var words = decodeURIComponent(path.replace(/^\/(en|es|pt|zh)\//, '').split('/').pop() || '')
      .replace(/\.md$/, '').split(/[-_.]+/).filter(Boolean).join(' ');
    if (!button || !words) return;
    button.textContent = L.searchFor + ' “' + words + '”';
    button.hidden = false;
    button.addEventListener('click', function () {
      var input = $('.search input');
      if (!input) return;
      input.value = words;
      input.dispatchEvent(new Event('input'));
      input.focus();
    });
  }

  function titleBlock(article, path, L) {
    var h1 = $('h1', article);
    if (!h1) return;
    var wrap = document.createElement('div');
    wrap.className = 'r4c-title';
    h1.parentNode.insertBefore(wrap, h1);
    wrap.appendChild(h1);
    var next = wrap.nextElementSibling;
    if (next && next.tagName === 'P' && !next.className) next.classList.add('r4c-lede');
    // breadcrumbs from the sidebar group
    var link = sidebarLinks().filter(function (a) { return samePath(hrefPath(a.getAttribute('href')), path); })[0];
    var group = link && groupOf(link);
    var parentLi = link && link.closest('li') && link.closest('li').parentNode.closest('li');
    var parent = parentLi && parentLi.parentNode.closest('li') ? $('a', parentLi) : null;
    var crumbs = document.createElement('ol');
    crumbs.className = 'r4c-crumbs';
    crumbs.setAttribute('aria-label', 'Breadcrumb');
    crumbs.innerHTML = '<li><a href="/' + current.lang + '/">' + L.docs + '</a></li>' +
      (group ? '<li>' + escapeHtml(group) + '</li>' : '') +
      (parent ? '<li><a href="' + parent.getAttribute('href') + '">' + escapeHtml(parent.textContent.trim()) + '</a></li>' : '') +
      '<li aria-current="page">' + escapeHtml(parent ? link.textContent.trim() : h1.textContent.replace(/\s+/g, ' ').trim()) + '</li>';
    wrap.parentNode.insertBefore(crumbs, wrap);
    frameworkSwitch(wrap, path, L);
  }

  // On a framework page, the same page for the other frameworks: one row of three positions, the current one on.
  function frameworkSwitch(before, path, L) {
    var m = FRAMEWORK_PATH.exec(path);
    if (!m) return;
    var nav = document.createElement('nav');
    nav.className = 'r4c-fw';
    nav.setAttribute('aria-label', L.framework);
    nav.innerHTML = Object.keys(FRAMEWORKS).map(function (fw) {
      var href = '/' + m[1] + '/guides/' + fw + (m[3] ? '-' + m[3] : '');
      return '<a href="' + href + '"' + (fw === m[2] ? ' aria-current="page"' : '') + '><span class="r4c-fw__lever" aria-hidden="true"></span>' +
        FRAMEWORKS[fw] + '</a>';
    }).join('');
    before.parentNode.insertBefore(nav, before);
  }

  var tocState = null;
  function buildToc(article, L) {
    var nav = $('.r4c-toc');
    if (!nav) {
      nav = document.createElement('nav');
      nav.className = 'r4c-toc';
      $('section.content').appendChild(nav);
    }
    var heads = $$('h2, h3', article).filter(function (h) {
      return h.id && !h.closest('.docsify-tabs, .r4c-callout, .r4c-home');
    });
    if (heads.filter(function (h) { return h.tagName === 'H3'; }).length > 40) {
      heads = heads.filter(function (h) { return h.tagName === 'H2'; });
    }
    nav.setAttribute('aria-label', L.onThisPage);
    if (heads.length < 2) { nav.innerHTML = ''; nav.hidden = true; tocState = null; return; }
    nav.hidden = false;
    var html = '<p class="r4c-toc__title">' + L.onThisPage + '</p><ul>';
    heads.forEach(function (h) {
      var a = $('a.anchor', h);
      var href = a ? a.getAttribute('href') : '#';
      html += '<li class="' + (h.tagName === 'H3' ? 'sub' : '') + '"><a href="' + href + '" data-id="' + h.id + '">' +
        escapeHtml(h.textContent.trim()) + '</a></li>';
    });
    nav.innerHTML = html + '</ul>';
    tocState = { heads: heads, links: $$('a', nav) };
    mobileToc(article, heads, L);
    spy();
  }
  // Below 1080px the side index is hidden: the same headings, top level only when there are many, folded under the title.
  function mobileToc(article, heads, L) {
    var old = $('.r4c-toc-m', article);
    if (old) old.remove();
    var top = heads.filter(function (h) { return h.tagName === 'H2'; });
    var list = top.length >= 3 && heads.length > 12 ? top : heads;
    if (list.length < 3) return;
    var box = document.createElement('details');
    box.className = 'r4c-toc-m';
    var html = '<summary>' + L.onThisPage + '<span>' + list.length + '</span></summary><ul>';
    list.forEach(function (h) {
      var a = $('a.anchor', h);
      html += '<li class="' + (h.tagName === 'H3' ? 'sub' : '') + '"><a href="' + (a ? a.getAttribute('href') : '#') + '">' +
        escapeHtml(h.textContent.trim()) + '</a></li>';
    });
    box.innerHTML = html + '</ul>';
    box.addEventListener('click', function (e) { if (e.target.closest('a')) box.open = false; });
    var after = $('.r4c-facts', article) || $('.r4c-lede', article) || $('.r4c-title', article);
    if (after && after.parentNode === article) article.insertBefore(box, after.nextSibling);
    else if (after) after.parentNode.insertBefore(box, after.nextSibling);
  }

  // ---------------------------------------------------------------- stack strip
  // Above a Java block whose one annotated method combines two or more policies: the order they nest in, read from
  // the annotations themselves, with @PolicyOrder applied. The fallback is always outermost.
  var STACK = ['Fallback', 'Retry', 'Hedge', 'CircuitBreaker', 'RateLimiter', 'AdaptiveLimit', 'Timeout', 'Bulkhead'];
  var LAYER = { RETRY: 'Retry', HEDGE: 'Hedge', CIRCUIT_BREAKER: 'CircuitBreaker', RATE_LIMITER: 'RateLimiter',
    ADAPTIVE_LIMIT: 'AdaptiveLimit', TIMEOUT: 'Timeout', BULKHEAD: 'Bulkhead' };
  function annotationGroups(code) {
    var groups = [], cur = null, depth = 0;
    code.split('\n').forEach(function (raw) {
      var line = raw.replace(/\/\/.*$/, '').trim();
      if (depth > 0 || line.charAt(0) === '@') {
        if (!cur) { cur = []; groups.push(cur); }
        cur.push(line);
        depth += (line.match(/\(/g) || []).length - (line.match(/\)/g) || []).length;
        if (depth < 0) depth = 0;
      } else if (line) {
        cur = null;
      }
    });
    return groups.map(function (g) { return g.join(' '); });
  }
  function nesting(text) {
    var found = STACK.filter(function (n) { return new RegExp('@' + n + '\\b').test(text); });
    var order = /@PolicyOrder\s*\(\s*\{([^}]*)\}/.exec(text);
    if (!order) return found;
    var moved = order[1].split(',').map(function (t) { return LAYER[t.trim().replace(/^Layer\./, '')]; })
      .filter(function (n) { return n && found.indexOf(n) >= 0; });
    if (!moved.length) return found;
    var at = Math.min.apply(null, moved.map(function (n) { return found.indexOf(n); }));
    var rest = found.filter(function (n) { return moved.indexOf(n) < 0; });
    var before = rest.filter(function (n) { return found.indexOf(n) < at; });
    var after = rest.filter(function (n) { return found.indexOf(n) > at; });
    return before.concat(moved, after);
  }
  function stackStrips(article, L) {
    $$('pre[data-lang="java"]', article).forEach(function (pre) {
      if (pre.closest('.r4c-compare, .r4c-home') || (pre.previousElementSibling &&
          pre.previousElementSibling.classList.contains('r4c-stack'))) return;
      var groups = annotationGroups(pre.textContent).map(nesting).filter(function (g) { return g.length; });
      if (groups.length !== 1 || groups[0].length < 2) return;
      var strip = document.createElement('div');
      strip.className = 'r4c-stack';
      strip.setAttribute('role', 'note');
      strip.setAttribute('aria-label', L.stack + ': ' + groups[0].join(', ') + ', ' + L.method);
      strip.innerHTML = '<span class="r4c-stack__t" aria-hidden="true">' + L.stack + '</span>' +
        groups[0].map(function (n) { return '<span class="r4c-stack__l" aria-hidden="true"><i></i>' + n + '</span>'; })
          .join('<span class="r4c-stack__a" aria-hidden="true">→</span>') +
        '<span class="r4c-stack__a" aria-hidden="true">→</span><span class="r4c-stack__m" aria-hidden="true">' + L.method + '</span>';
      pre.parentNode.insertBefore(strip, pre);
    });
  }

  function spy() {
    if (!tocState) return;
    var active = null;
    tocState.heads.forEach(function (h) { if (h.getBoundingClientRect().top < 160) active = h; });
    if (!active) active = tocState.heads[0];
    tocState.links.forEach(function (a) {
      if (a.getAttribute('data-id') === active.id) a.setAttribute('aria-current', 'true'); else a.removeAttribute('aria-current');
    });
  }
  var spyQueued = false;
  window.addEventListener('scroll', function () {
    if (spyQueued) return;
    spyQueued = true;
    requestAnimationFrame(function () { spyQueued = false; spy(); });
  }, { passive: true });

  function pageFooter(article, vm, L) {
    var path = vm.route.path;
    var links = sidebarLinks();
    var idx = -1;
    links.forEach(function (a, i) { if (idx < 0 && samePath(hrefPath(a.getAttribute('href')), path)) idx = i; });
    var out = document.createElement('footer');
    out.className = 'r4c-page-footer';
    var html = '';
    if (idx >= 0) {
      var prev = links[idx - 1], next = links[idx + 1];
      var cell = function (a, cls, label) {
        if (!a) return '<span></span>';
        return '<a class="' + cls + '" href="' + a.getAttribute('href') + '"><small>' + label +
          (groupOf(a) ? ' · ' + escapeHtml(groupOf(a)) : '') + '</small><b>' + escapeHtml(a.textContent.trim()) + '</b></a>';
      };
      html += '<nav class="r4c-pager" aria-label="Pages">' + cell(prev, 'prev', L.previous) + cell(next, 'next', L.next) + '</nav>';
    }
    var other = current.lang === 'en' ? 'es' : 'en';  // English pages link to Spanish, the others to English
    var file = (vm.route.file || '').replace(/^\//, '');
    html += '<div class="r4c-page-meta">' +
      '<a href="https://github.com/' + REPO + '/edit/' + BRANCH + '/docs/' + file + '">' +
      svg('<path d="M4 20h4L19 9l-4-4L4 16z"/><path d="M13.5 6.5l4 4"/>') + L.edit + '</a>' +
      '<a href="' + path.replace(LANG_PREFIX, '/' + other + '/') + '" lang="' + LANG_TAG[other] + '">' + L.otherLang + '</a></div>';
    out.innerHTML = html;
    article.appendChild(out);
  }

  // <compose> The landing page's breaker panel: the class the processor writes for PaymentClient.charge with the
  // switched-on policies. Each layer is a template copied from the processor's real output (1.4.0); the composition
  // (outermost layer inlined in the public method, one private method per further layer, a fallback folded into a
  // retry's give-up branch) is checked against the processor for all 127 combinations of the seven sync policies.
  var COMPOSE = (function () {
    var ORDER = ['fallback', 'retry', 'cb', 'rateLimiter', 'adaptive', 'timeout', 'bulkhead'];
    var NAME = { fallback: 'fallback', retry: 'retry', cb: 'circuitBreaker', rateLimiter: 'rateLimiter',
      adaptive: 'adaptiveLimit', timeout: 'timeout', bulkhead: 'bulkhead' };
    var TYPE = { fallback: 'FallbackPolicy', retry: 'RetryPolicy', cb: 'CircuitBreakerPolicy', rateLimiter: 'RateLimiterPolicy',
      adaptive: 'AdaptiveLimitPolicy', timeout: 'TimeoutPolicy', bulkhead: 'BulkheadPolicy' };
    var ANNOTATION = { fallback: '@Fallback(method = "pending")', retry: '@Retry(maxAttempts = 3, delay = "200ms")',
      cb: '@CircuitBreaker', rateLimiter: '@RateLimiter(permits = 100, period = "1s")', adaptive: '@AdaptiveLimit',
      timeout: '@Timeout("2s")', bulkhead: '@Bulkhead(maxConcurrent = 20)' };
    function ind(lines, n) { var p = new Array(n + 1).join(' '); return lines.map(function (l) { return l ? p + l : l; }); }
    function fallbackCatch(t) {
      return ['if (!this.fallback0.handles(r4c$e)) {', '    throw r4c$e;', '}',
        'if (r4c$e instanceof ' + t.E + ' r4c$f0) {', '    return this.delegate.pending(p0, r4c$f0);', '}', 'throw r4c$e;'];
    }
    // The statements of one layer, `next` being the call to the layer inside it.
    function body(layer, next, t, withFallback) {
      var P = t.P, R = t.R;
      switch (layer) {
        case 'fallback':
          return ['try {', '    return ' + next + ';', '} catch (' + t.T + ' r4c$e) {'].concat(ind(fallbackCatch(t), 4), ['}']);
        case 'retry':
          return ['final ' + P + 'RetryPolicy r4c$retry = this.retry0;', 'final long r4c$start = r4c$retry.start();',
            'long r4c$attemptStart = r4c$start;', 'int r4c$attempts = 0;', 'while (true) {', '    try {', '        final ' + R + ' r4c$value = ' + next + ';',
            '        if (r4c$start != 0L) {', '            r4c$retry.onSuccess(r4c$attempts, r4c$start, r4c$attemptStart);', '        }',
            '        return r4c$value;', '    } catch (' + t.T + ' r4c$e) {',
            '        final long r4c$delay = r4c$retry.onFailure(++r4c$attempts, r4c$e, r4c$start, r4c$attemptStart);',
            '        if (r4c$delay < 0 || (r4c$attemptStart = r4c$retry.pause(r4c$delay, r4c$attempts, r4c$start)) == 0L) {']
            .concat(ind(withFallback ? fallbackCatch(t) : ['throw r4c$e;'], 12), ['        }', '    }', '}']);
        case 'cb':
          return ['final ' + P + 'CircuitBreakerPolicy r4c$cb = this.circuitBreaker0;', 'final long r4c$token = r4c$cb.acquire();',
            'if (r4c$token < 0) {', '    throw r4c$cb.rejection();', '}', 'final long r4c$started = r4c$cb.startTimer();', 'try {',
            '    final ' + R + ' r4c$result = ' + next + ';', '    r4c$cb.onSuccess(r4c$token, r4c$started);', '    return r4c$result;',
            '} catch (' + t.T + ' r4c$e) {', '    r4c$cb.onFailure(r4c$token, r4c$started, r4c$e);', '    throw r4c$e;', '}'];
        case 'rateLimiter':
          return ['final ' + P + 'RateLimiterPolicy r4c$rateLimiter = this.rateLimiter0;', 'if (!r4c$rateLimiter.tryAcquire()) {',
            '    throw r4c$rateLimiter.rejection();', '}', 'return ' + next + ';'];
        case 'adaptive':
          return ['final ' + P + 'AdaptiveLimitPolicy r4c$adaptiveLimit = this.adaptiveLimit0;',
            'final long r4c$start = r4c$adaptiveLimit.acquire();', 'final ' + R + ' r4c$result;', 'try {', '    r4c$result = ' + next + ';',
            '} catch (' + t.T + ' r4c$e) {', '    r4c$adaptiveLimit.onFailure(r4c$start, r4c$e);', '    throw r4c$e;', '}',
            'r4c$adaptiveLimit.onSuccess(r4c$start);', 'return r4c$result;'];
        case 'timeout':
          return ['final ' + P + 'TimeoutPolicy r4c$timeout = this.timeout0;',
            'final ' + P + 'TimeoutPolicy.Scope r4c$scope = r4c$timeout.enter();', 'final ' + R + ' r4c$result;', 'try {',
            '    r4c$result = ' + next + ';', '} catch (' + t.T + ' r4c$e) {', '    r4c$timeout.failed(r4c$scope, r4c$e);', '    throw r4c$e;', '}',
            'r4c$timeout.succeeded(r4c$scope);', 'return r4c$result;'];
        case 'bulkhead':
          return ['final ' + P + 'BulkheadPolicy r4c$bulkhead = this.bulkhead0;', 'if (!r4c$bulkhead.tryEnter()) {',
            '    throw r4c$bulkhead.rejection();', '}', 'try {', '    return ' + next + ';', '} finally {', '    r4c$bulkhead.exit();', '}'];
      }
    }
    /*
     * The members of the generated class for the given layers, as blocks of lines: {layer, lines}. `t` names the
     * types: R(eceipt), O(rder), T(hrowable), E(xception), P (the policies' package prefix), I (the interface).
     */
    function members(on, t) {
      var layers = ORDER.filter(function (l) { return on.indexOf(l) >= 0; });
      if (!layers.length) return [];
      var blocks = [{ layer: null, lines: ['private final ' + t.I + ' delegate;'].concat(layers.map(function (l) {
        return 'private final ' + t.P + TYPE[l] + ' ' + NAME[l] + '0;';
      })) }];
      // Methods: the public one holds the first layer (and a retry right after a fallback); each other layer is its own.
      var groups = [], i = 0;
      while (i < layers.length) {
        if (layers[i] === 'fallback' && layers[i + 1] === 'retry') { groups.push(['fallback', 'retry']); i += 2; }
        else groups.push([layers[i++]]);
      }
      groups.forEach(function (g, k) {
        var inner = groups[k + 1];
        var next = inner ? 'this.r4c$' + NAME[inner[inner.length - 1]] + '0(p0)' : 'this.delegate.charge(p0)';
        var main = g[g.length - 1];
        var head = k === 0 ? ['@Override', 'public ' + t.R + ' charge(' + t.O + ' p0) {']
          : ['private ' + t.R + ' r4c$' + NAME[main] + '0(' + t.O + ' p0) {'];
        blocks.push({ layer: main, also: g.length > 1 ? g[0] : null,
          lines: head.concat(ind(body(main, next, t, g.length > 1), 4), ['}']) });
      });
      if (on.indexOf('fallback') >= 0) {
        blocks.push({ layer: null, lines: ['@Override', 'public ' + t.R + ' pending(' + t.O + ' p0, ' + t.E + ' p1) {',
          '    return this.delegate.pending(p0, p1);', '}'] });
      }
      return blocks;
    }
    var KW = /^(public|private|final|class|interface|implements|return|this|new|try|catch|finally|throw|if|while|true|false|int|long|default|instanceof)$/;
    function esc(s) { return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'); }
    // Java syntax colours, with the classes of the landing page's other code.
    function hl(line) {
      return line.replace(/(\/\/.*$)|("(?:[^"\\]|\\.)*")|(@\w+)|([A-Za-z_$][\w$]*(?:\.[A-Z][\w$]*)*)|(\d+L?)|([^"@\/\w$]+|\/)/g,
        function (all, c, s, a, id, n, other) {
          if (c) return '<span class="c">' + esc(c) + '</span>';
          if (s) return '<span class="s">' + esc(s) + '</span>';
          if (a) return '<span class="a">' + a + '</span>';
          if (id) return KW.test(id) ? '<span class="k">' + id + '</span>' : /^[A-Z]/.test(id) ? '<span class="t">' + id + '</span>' : id;
          if (n) return '<span class="n">' + n + '</span>';
          return esc(other || all);
        });
    }
    var SHORT = { R: 'Receipt', O: 'Order', T: 'Throwable', E: 'Exception', P: '', I: 'PaymentClient' };
    function on(list) { return ORDER.filter(function (l) { return list.indexOf(l) >= 0; }); }
    // The "You write" pane: the interface, each annotation focusable and tied to its layer.
    function sourceHtml(list) {
      var layers = on(list), out = ['<span class="k">public interface</span> <span class="t">PaymentClient</span> {', ''];
      layers.forEach(function (l) {
        out.push('    <span class="hot" tabindex="0" data-layer="' + l + '">' + hl(ANNOTATION[l]) + '</span>');
      });
      out.push('    ' + hl('Receipt charge(Order order);'));
      if (layers.indexOf('fallback') >= 0) {
        out.push('', hl('    default Receipt pending(Order order, Exception failure) {'),
          hl('        return Receipt.pending(order);'), '    }');
      }
      return out.concat(['}', '', hl('// once, at startup'), hl('ResilienceRegistry registry ='),
        hl('        ResilienceRegistry.builder().build();'), hl('PaymentClient client = Resilient.of('),
        hl('        PaymentClient.class, new HttpPaymentClient(), registry);'), '', hl('client.charge(order);')]).join('\n');
    }
    // The "The processor writes" pane, abridged: short type names and the constructor left out.
    function generatedHtml(list) {
      var blocks = members(list, SHORT);
      if (!blocks.length) return '';
      var out = [hl('// Generated by the resilience4cata annotation processor. Do not edit.'),
        hl('public final class PaymentClient$Resilient implements PaymentClient {'), ''], lastIsLayer = false;
      blocks.forEach(function (b, i) {
        lastIsLayer = !!b.layer;
        var lines = ind(b.lines, 4).map(hl);
        if (i === 0) lines.push('    ' + hl('// … constructor: each policy resolved once from the registry'));
        if (b.layer) {
          out.push('<span class="blk" data-layer="' + b.layer + '"' + (b.also ? ' data-also="' + b.also + '"' : '') + '>' +
            lines.join('\n') + '\n</span>');
        } else {
          out.push(lines.join('\n') + '\n');
        }
      });
      // A .blk is display: block, so the line feed that ends it already ends its last line: one more would show
      // as an empty line before the closing brace.
      return out.join('\n').replace(/\n+$/, '') + (lastIsLayer ? '}' : '\n}');
    }
    return { ORDER: ORDER, ANNOTATION: ANNOTATION, members: members, indent: ind, sourceHtml: sourceHtml, generatedHtml: generatedHtml };
  })();
  // </compose>

  // ---------------------------------------------------------------- landing page behaviour
  function initLanding(article) {
    var board = $('.r4c-board', article);
    if (board) {
      var compile = $('.r4c-compile', board);
      var srcPre = $('.r4c-pane-src pre', board), gen = $('.r4c-pane-gen pre', board), empty = $('.r4c-empty', board);
      var switches = $$('.mcb[role="switch"]', board);
      var smooth = !(window.matchMedia && matchMedia('(prefers-reduced-motion: reduce)').matches);
      var on = function () {
        return switches.filter(function (b) { return b.getAttribute('aria-checked') === 'true'; })
          .map(function (b) { return b.getAttribute('data-layer'); });
      };
      var reveal = function (layer) {
        var blk = gen && $('.blk[data-layer="' + layer + '"], .blk[data-also="' + layer + '"]', gen);
        if (blk) gen.scrollTo({ top: blk.offsetTop - 12, behavior: smooth ? 'smooth' : 'auto' });
        return blk;
      };
      var activate = function (layer, scroll) {
        if (layer) board.setAttribute('data-active', layer); else board.removeAttribute('data-active');
        if (layer && scroll) reveal(layer);
      };
      // Hovering or focusing an annotation, a breaker or a generated method lights the other two.
      var wire = function () {
        $$('.hot', srcPre).forEach(function (h) {
          var l = h.getAttribute('data-layer');
          h.addEventListener('mouseenter', function () { activate(l, true); });
          h.addEventListener('focus', function () { activate(l, true); });
          h.addEventListener('mouseleave', function () { activate(null); });
          h.addEventListener('blur', function () { activate(null); });
        });
        $$('.blk', gen).forEach(function (blk) {
          blk.addEventListener('mouseenter', function () { activate(blk.getAttribute('data-layer'), false); });
          blk.addEventListener('mouseleave', function () { activate(null); });
        });
      };
      var render = function (changed) {
        var list = on();
        compile.setAttribute('data-on', list.join(' '));
        srcPre.innerHTML = COMPOSE.sourceHtml(list);
        var html = COMPOSE.generatedHtml(list);
        gen.hidden = !html;
        empty.hidden = !!html;
        gen.innerHTML = html;
        wire();
        if (changed && list.indexOf(changed) >= 0) {
          var blk = reveal(changed);
          if (blk) blk.classList.add('fresh');
          var hot = $('.hot[data-layer="' + changed + '"]', srcPre);
          if (hot) hot.classList.add('fresh');
        }
      };
      switches.forEach(function (b) {
        var l = b.getAttribute('data-layer');
        b.addEventListener('click', function () {
          b.setAttribute('aria-checked', String(b.getAttribute('aria-checked') !== 'true'));
          render(l);
        });
        b.addEventListener('mouseenter', function () { if (b.getAttribute('aria-checked') === 'true') activate(l, true); });
        b.addEventListener('mouseleave', function () { activate(null); });
      });
      // The page arrives with the static default; render once so the panes match the switches exactly.
      render(null);
      // Once per load, the breakers that start on are thrown in order, outermost first: the order a call meets them.
      if (smooth && !board.hasAttribute('data-booted')) {
        board.setAttribute('data-booted', '');
        board.classList.add('is-booting');
        switches.forEach(function (b, i) { b.style.setProperty('--boot-i', String(i)); });
        requestAnimationFrame(function () { requestAnimationFrame(function () {
          board.classList.remove('is-booting');
          setTimeout(function () { board.setAttribute('data-boot-done', ''); }, switches.length * 90 + 500);
        }); });
      }
    }
    $$('.r4c-install', article).forEach(function (group) {
      var tabs = $$('[role="tab"]', group);
      var select = function (label) {
        tabs.forEach(function (t) {
          var on = t.getAttribute('data-tab') === label;
          t.setAttribute('aria-selected', String(on));
          t.tabIndex = on ? 0 : -1;
          var panel = document.getElementById(t.getAttribute('aria-controls'));
          if (panel) panel.hidden = !on;
        });
      };
      var pref = preferredTab(tabs.map(function (t) { return t.getAttribute('data-tab'); }));
      if (pref) select(pref);
      tabs.forEach(function (t, i) {
        t.addEventListener('click', function () { select(t.getAttribute('data-tab')); rememberTab(t.getAttribute('data-tab')); });
        t.addEventListener('keydown', function (e) {
          var d = e.key === 'ArrowRight' ? 1 : e.key === 'ArrowLeft' ? -1 : 0;
          if (!d) return;
          var n = tabs[(i + d + tabs.length) % tabs.length];
          n.click(); n.focus();
        });
      });
      var copy = $('.r4c-copy', group);
      if (copy) {
        copy.addEventListener('click', function () {
          var pre = $$('pre', group).filter(function (p) { return !p.closest('[hidden]'); })[0];
          var L = I18N[current.lang];
          var done = function (text) {
            copy.textContent = text;
            copy.setAttribute('data-done', '');
            setTimeout(function () { copy.textContent = L.copy; copy.removeAttribute('data-done'); }, 1600);
          };
          if (navigator.clipboard && pre) navigator.clipboard.writeText(pre.innerText).then(function () { done(L.copied); }, function () { done('…'); });
        });
      }
    });
  }

  // ---------------------------------------------------------------- header
  function updateHeader(path) {
    var L = I18N[current.lang];
    root.lang = LANG_TAG[current.lang];
    $$('.r4c-lang a').forEach(function (a) {
      var l = a.getAttribute('data-lang');
      var target = path === '/' ? '/' + l + '/' : path.replace(LANG_PREFIX, '/' + l + '/');
      a.setAttribute('href', target);
      if (l === current.lang) a.setAttribute('aria-current', 'true'); else a.removeAttribute('aria-current');
    });
    var brand = $('.r4c-brand');
    if (brand) brand.setAttribute('href', '/' + current.lang + '/');
    var section = sectionOf(path);
    $$('.r4c-nav a').forEach(function (a) {
      var k = a.getAttribute('data-nav');
      a.textContent = L.nav[k];
      a.setAttribute('href', '/' + current.lang + '/' + SECTION_HOME[k]);
      if (k === section) a.setAttribute('aria-current', 'page'); else a.removeAttribute('aria-current');
    });
    var menu = $('.r4c-menu');
    if (menu) menu.setAttribute('aria-label', L.menu);
    var langButton = $('.r4c-lang-button');
    if (langButton) {
      $('.r4c-lang-code', langButton).textContent = LANG_CODE[current.lang];
      langButton.setAttribute('aria-label', L.language + ': ' + LANG_NAME[current.lang]);
      $('.r4c-lang').setAttribute('aria-label', L.language);
    }
    drawerNav(L);
    var skip = $('.r4c-skip');
    if (skip) skip.textContent = L.skip;
    updateThemeButton();
  }

  /** The header section of a page: its sidebar group's, else the blog's (project), else none (landing, 404). */
  function sectionOf(path) {
    if (isLanding(path)) return '';
    var link = sidebarLinks().filter(function (a) { return samePath(hrefPath(a.getAttribute('href')), path); })[0];
    if (link) {
      var group = link.closest('.sidebar-nav > ul > li');
      return group ? sectionOfGroup(group) : sectionOfHref(link.getAttribute('href'));
    }
    if (/\/blog\//.test(path)) return 'project';
    return FRAMEWORK_PATH.test(path) ? 'frameworks' : '';
  }
  function sectionOfGroup(li) {
    var a = $('a', li);
    return a ? sectionOfHref(a.getAttribute('href')) : 'project';
  }
  // Only the current section's groups; within them, only the open framework's pages.
  function scopeSidebar(path) {
    var section = sectionOf(path);
    $$('.sidebar-nav > ul > li').forEach(function (li) {
      var s = sectionOfGroup(li);
      li.setAttribute('data-section', s);
      li.hidden = s === 'langs' || (!!section && s !== section);
    });
    $$('.sidebar-nav > ul > li > ul > li').forEach(function (li) {
      var sub = li.querySelector(':scope > ul:not(.app-sub-sidebar)');
      if (!sub) return;
      var a = $('a', li);
      var here = samePath(hrefPath(a ? a.getAttribute('href') : ''), path) ||
        $$('a', sub).some(function (x) { return samePath(hrefPath(x.getAttribute('href')), path); });
      li.classList.add('r4c-tree');
      li.classList.toggle('r4c-open', here);
    });
  }

  // Docsify links a folder's README.md as /x/README; the page's URL is /x/.
  function readmeLinks() {
    $$('a[href]').forEach(function (a) {
      var h = a.getAttribute('href');
      if (/^\/(en|es|pt|zh)\/(.*\/)?README(\?|$)/.test(h)) a.setAttribute('href', h.replace(/README(?=\?|$)/, ''));
    });
  }

  function closeMenu() {
    document.body.classList.remove('close');
    var m = $('.r4c-menu');
    if (m) m.setAttribute('aria-expanded', 'false');
  }

  // On narrow screens the header's links move into the drawer, above the page tree.
  function drawerNav(L) {
    var sidebar = $('.sidebar');
    var header = $('.r4c-nav');
    if (!sidebar || !header) return;
    var drawer = $('.r4c-drawer', sidebar);
    if (!drawer) {
      drawer = document.createElement('nav');
      drawer.className = 'r4c-drawer';
      sidebar.insertBefore(drawer, sidebar.firstChild);
    }
    drawer.setAttribute('aria-label', L.menu);
    var github = $('.r4c-github');
    drawer.innerHTML = $$('a', header).map(function (a) { return a.outerHTML; }).join('')
      + (github ? '<a class="r4c-drawer-github" href="' + github.getAttribute('href') + '">GitHub</a>' : '');
  }

  function setLangMenu(open) {
    var wrap = $('.r4c-langs');
    var button = $('.r4c-lang-button');
    if (!wrap || !button) return;
    wrap.classList.toggle('open', open);
    button.setAttribute('aria-expanded', String(open));
  }

  // ---------------------------------------------------------------- docsify plugin
  function plugin(hook, vm) {
    hook.beforeEach(function (md) {
      var path = vm.route.path;
      current.path = path;
      current.lang = langOf(path);
      var body = document.body;
      body.classList.toggle('r4c-landing', isLanding(path));
      body.classList.toggle('r4c-doc', !isLanding(path));
      return md;
    });

    hook.afterEach(function (html, next) {
      next(compareBlocks(html, I18N[langOf(vm.route.path)]));
    });

    hook.doneEach(function () {
      var path = vm.route.path;
      if (movedSection(path, location.search, '')) { location.replace(movedSection(path, location.search, '')); return; }
      readmeLinks();
      scopeSidebar(path);
      var L = I18N[current.lang];
      var article = $('.markdown-section');
      updateHeader(path);
      closeMenu();
      // clear a finished search
      var input = $('.search input');
      if (input && input.value) { input.value = ''; input.dispatchEvent(new Event('input')); }
      if (!article) return;
      if (isLanding(path)) {
        document.title = LANDING_TITLE[current.lang];
        initLanding(article);
        buildToc(document.createElement('div'), L);
        if (path === '/') {
          var lang = store.get('r4c-lang') || navigator.language || 'en';
          location.replace('/' + siteLang(lang) + '/');
        }
        return;
      }
      callouts(article, L);
      wrapTables(article);
      factsStrips(article);
      stackStrips(article, L);
      var notFound = !!$('.r4c-404', article);
      document.body.classList.toggle('r4c-nf', notFound);
      if (notFound) searchButton(article, path, L);
      if (!notFound) titleBlock(article, path, L);
      // Same title as the pre-rendered page (site/…/SiteGenerator), not Docsify's sidebar label.
      var h1 = $('h1', article);
      if (h1 && !notFound) document.title = h1.textContent.replace(/\s+/g, ' ').trim() + ' · resilience4cata';
      buildToc(article, L);
      if (!notFound) pageFooter(article, vm, L);
      renderMermaid();
    });

    hook.mounted(function () {
      var slot = $('.r4c-search-slot');
      var search = $('.sidebar .search') || $('div.search');
      if (slot && search) slot.appendChild(search);
      var panel = $('.results-panel');
      if (panel) {
        new MutationObserver(function () {
          var input = $('.search input');
          polishResults(panel, input ? input.value : '');
        }).observe(panel, { childList: true });
      }
      var theme = $('.r4c-theme');
      if (theme) theme.addEventListener('click', cycleTheme);
      var menu = $('.r4c-menu');
      var sidebar = $('.sidebar');
      if (sidebar) sidebar.id = 'r4c-sidebar';
      if (menu) {
        menu.addEventListener('click', function (e) {
          e.stopPropagation();
          var open = document.body.classList.toggle('close');
          menu.setAttribute('aria-expanded', String(open));
          if (open) {
            setLangMenu(false);
            var first = $('.sidebar .r4c-drawer a');
            if (e.detail === 0 && first && first.offsetParent) first.focus({ preventScroll: true }); // keyboard only
          }
        });
      }
      var langButton = $('.r4c-lang-button');
      if (langButton) {
        langButton.addEventListener('click', function (e) {
          e.stopPropagation();
          var open = langButton.getAttribute('aria-expanded') !== 'true';
          setLangMenu(open);
          if (open) closeMenu();
          var target = open && e.detail === 0 && $('.r4c-lang a[aria-current]');
          if (target) target.focus(); // keyboard only
        });
        $('.r4c-langs').addEventListener('focusout', function (e) {
          if (e.relatedTarget && !e.currentTarget.contains(e.relatedTarget)) setLangMenu(false);
        });
      }
      document.addEventListener('click', function (e) {
        if (e.target.closest && !e.target.closest('.r4c-langs')) setLangMenu(false);
        if (!document.body.classList.contains('close')) return;
        if (e.target.closest && e.target.closest('.sidebar, .r4c-menu')) return;
        closeMenu();
      });
      document.addEventListener('keydown', function (e) {
        if (e.key !== 'Escape') return;
        var langs = $('.r4c-langs');
        if (langs && langs.classList.contains('open')) {
          setLangMenu(false);
          if (langButton) langButton.focus();
        } else if (document.body.classList.contains('close')) {
          closeMenu();
          if (menu) menu.focus();
        }
      });
      $$('.r4c-lang a').forEach(function (a) {
        a.addEventListener('click', function () { store.set('r4c-lang', a.getAttribute('data-lang')); setLangMenu(false); });
      });
      var skip = $('.r4c-skip');
      if (skip) {
        skip.addEventListener('click', function (e) {
          e.preventDefault();
          var main = $('#main');
          if (main) { main.setAttribute('tabindex', '-1'); main.focus(); }
        });
      }
      document.addEventListener('keydown', function (e) {
        var input = $('.search input');
        if (!input) return;
        var tag = (document.activeElement && document.activeElement.tagName) || '';
        if (((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') || (e.key === '/' && !/INPUT|TEXTAREA|SELECT/.test(tag))) {
          e.preventDefault();
          input.focus();
          input.select();
        } else if (e.key === 'Escape' && document.activeElement === input) {
          input.value = '';
          input.dispatchEvent(new Event('input'));
          input.blur();
        }
      });
    });
  }

  window.R4C = { mermaidBlock: mermaidBlock, renderMermaid: renderMermaid };
  window.$docsify = window.$docsify || {};
  window.$docsify.plugins = (window.$docsify.plugins || []).concat(plugin);
})();
