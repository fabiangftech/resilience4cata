<div class="r4c-home">
<section class="hero" aria-labelledby="r4c-hero-title">
  <div class="wrap">
    <div class="hero-head">
      <h1 id="r4c-hero-title">Resiliência,<br>compilada.</h1>
      <div class="hero-side">
        <p class="sub">Anote uma interface Java com retry, circuit breaker, timeout e companhia. Em tempo de compilação, um processador de anotações escreve o Java simples que os aplica. Sem proxies, sem reflection, sem framework.</p>
        <div class="ctas">
          <a class="btn btn-primary" href="/pt/start/quickstart">Começar</a>
          <a class="btn btn-quiet" href="/pt/?id=benchmarks">Ver os benchmarks</a>
        </div>
      </div>
    </div>
    <ul class="facts">
      <li><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" aria-hidden="true"><path d="M5 12l5 5 9-10"/></svg><span>Java 21+</span></li>
      <li><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" aria-hidden="true"><path d="M5 12l5 5 9-10"/></svg><span>Funciona sem Spring, CDI ou AspectJ</span></li>
      <li><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" aria-hidden="true"><path d="M5 12l5 5 9-10"/></svg><span>Sync, <code>CompletionStage</code>, <code>Mono</code> e <code>Flux</code></span></li>
      <li><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" aria-hidden="true"><path d="M5 12l5 5 9-10"/></svg><span>Imagem nativa do GraalVM</span></li>
      <li><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" aria-hidden="true"><path d="M5 12l5 5 9-10"/></svg><span>Apache 2.0</span></li>
    </ul>
    <div class="r4c-board">
      <div class="r4c-rail" role="group" aria-labelledby="r4c-rail-cap">
        <p class="r4c-rail-cap" id="r4c-rail-cap">Ligue e desligue políticas. Da esquerda para a direita é a ordem em que uma chamada passa por elas, e a classe à direita é o que o processador escreve para essa combinação.</p>
        <div class="r4c-modules">
          <button type="button" class="mcb" role="switch" aria-checked="false" data-layer="fallback" aria-label="@Fallback"><span class="mcb-name" aria-hidden="true">@Fallback</span><span class="mcb-case" aria-hidden="true"><span class="mcb-mark">I</span><span class="mcb-slot"><span class="mcb-lever"></span></span><span class="mcb-mark">O</span></span></button>
          <button type="button" class="mcb" role="switch" aria-checked="true" data-layer="retry" aria-label="@Retry"><span class="mcb-name" aria-hidden="true">@Retry</span><span class="mcb-case" aria-hidden="true"><span class="mcb-mark">I</span><span class="mcb-slot"><span class="mcb-lever"></span></span><span class="mcb-mark">O</span></span></button>
          <span class="mcb" aria-disabled="true" data-layer="hedge"><span class="mcb-name">@Hedge</span><span class="mcb-case" aria-hidden="true"><span class="mcb-mark">I</span><span class="mcb-slot"><span class="mcb-lever"></span></span><span class="mcb-mark">O</span></span><span class="mcb-note">só métodos async</span></span>
          <button type="button" class="mcb" role="switch" aria-checked="true" data-layer="cb" aria-label="@CircuitBreaker"><span class="mcb-name" aria-hidden="true">@Circuit<wbr>Breaker</span><span class="mcb-case" aria-hidden="true"><span class="mcb-mark">I</span><span class="mcb-slot"><span class="mcb-lever"></span></span><span class="mcb-mark">O</span></span></button>
          <button type="button" class="mcb" role="switch" aria-checked="false" data-layer="rateLimiter" aria-label="@RateLimiter"><span class="mcb-name" aria-hidden="true">@Rate<wbr>Limiter</span><span class="mcb-case" aria-hidden="true"><span class="mcb-mark">I</span><span class="mcb-slot"><span class="mcb-lever"></span></span><span class="mcb-mark">O</span></span></button>
          <button type="button" class="mcb" role="switch" aria-checked="false" data-layer="adaptive" aria-label="@AdaptiveLimit"><span class="mcb-name" aria-hidden="true">@Adaptive<wbr>Limit</span><span class="mcb-case" aria-hidden="true"><span class="mcb-mark">I</span><span class="mcb-slot"><span class="mcb-lever"></span></span><span class="mcb-mark">O</span></span></button>
          <button type="button" class="mcb" role="switch" aria-checked="true" data-layer="timeout" aria-label="@Timeout"><span class="mcb-name" aria-hidden="true">@Timeout</span><span class="mcb-case" aria-hidden="true"><span class="mcb-mark">I</span><span class="mcb-slot"><span class="mcb-lever"></span></span><span class="mcb-mark">O</span></span></button>
          <button type="button" class="mcb" role="switch" aria-checked="false" data-layer="bulkhead" aria-label="@Bulkhead"><span class="mcb-name" aria-hidden="true">@Bulkhead</span><span class="mcb-case" aria-hidden="true"><span class="mcb-mark">I</span><span class="mcb-slot"><span class="mcb-lever"></span></span><span class="mcb-mark">O</span></span></button>
        </div>
        <p class="r4c-flow" aria-hidden="true"><code>client.charge(order)</code><span class="r4c-flow-line"></span><code>HttpPaymentClient.charge</code></p>
      </div>
      <div class="r4c-compile" aria-label="Interface anotada e a classe que o processador gera a partir dela" data-on="retry cb timeout">
        <div class="r4c-pane r4c-pane-src">
          <div class="r4c-pane-head"><strong>Você escreve</strong><code>PaymentClient.java</code></div>
<pre><span class="k">public interface</span> <span class="t">PaymentClient</span> {
<span></span>
    <span class="hot" tabindex="0" data-layer="retry"><span class="a">@Retry</span>(maxAttempts = <span class="n">3</span>, delay = <span class="s">"200ms"</span>)</span>
    <span class="hot" tabindex="0" data-layer="cb"><span class="a">@CircuitBreaker</span></span>
    <span class="hot" tabindex="0" data-layer="timeout"><span class="a">@Timeout</span>(<span class="s">"2s"</span>)</span>
    <span class="t">Receipt</span> charge(<span class="t">Order</span> order);
}
<span></span>
<span class="c">// once, at startup</span>
<span class="t">ResilienceRegistry</span> registry =
        <span class="t">ResilienceRegistry</span>.builder().build();
<span class="t">PaymentClient</span> client = <span class="t">Resilient</span>.of(
        <span class="t">PaymentClient</span>.<span class="k">class</span>, <span class="k">new</span> <span class="t">HttpPaymentClient</span>(), registry);
<span></span>
client.charge(order);</pre>
        </div>
        <div class="r4c-gutter" aria-hidden="true">
          <svg viewBox="0 0 64 120" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M4 60h18"/><circle cx="24" cy="60" r="2.5" fill="currentColor"/><path d="M26 58 L40 46"/><circle cx="42" cy="60" r="2.5"/><path d="M45 60h15"/><path d="M54 54l6 6-6 6"/></svg>
          <span><b>javac</b><br>+ processador</span>
        </div>
        <div class="r4c-pane r4c-pane-gen">
          <div class="r4c-pane-head"><strong>O processador escreve</strong><code>PaymentClient$Resilient.java</code></div>
<pre aria-live="polite"><span class="c">// Generated by the resilience4cata annotation processor. Do not edit.</span>
<span class="k">public</span> <span class="k">final</span> <span class="k">class</span> <span class="t">PaymentClient$Resilient</span> <span class="k">implements</span> <span class="t">PaymentClient</span> {
<span></span>
    <span class="k">private</span> <span class="k">final</span> <span class="t">PaymentClient</span> delegate;
    <span class="k">private</span> <span class="k">final</span> <span class="t">RetryPolicy</span> retry0;
    <span class="k">private</span> <span class="k">final</span> <span class="t">CircuitBreakerPolicy</span> circuitBreaker0;
    <span class="k">private</span> <span class="k">final</span> <span class="t">TimeoutPolicy</span> timeout0;
    <span class="c">// … constructor: each policy resolved once from the registry</span>
<span></span>
<span class="blk" data-layer="retry">    <span class="a">@Override</span>
    <span class="k">public</span> <span class="t">Receipt</span> charge(<span class="t">Order</span> p0) {
        <span class="k">final</span> <span class="t">RetryPolicy</span> r4c$retry = <span class="k">this</span>.retry0;
        <span class="k">final</span> <span class="k">long</span> r4c$start = r4c$retry.start();
        <span class="k">long</span> r4c$attemptStart = r4c$start;
        <span class="k">int</span> r4c$attempts = <span class="n">0</span>;
        <span class="k">while</span> (<span class="k">true</span>) {
            <span class="k">try</span> {
                <span class="k">final</span> <span class="t">Receipt</span> r4c$value = <span class="k">this</span>.r4c$circuitBreaker0(p0);
                <span class="k">if</span> (r4c$start != <span class="n">0L</span>) {
                    r4c$retry.onSuccess(r4c$attempts, r4c$start, r4c$attemptStart);
                }
                <span class="k">return</span> r4c$value;
            } <span class="k">catch</span> (<span class="t">Throwable</span> r4c$e) {
                <span class="k">final</span> <span class="k">long</span> r4c$delay = r4c$retry.onFailure(++r4c$attempts, r4c$e, r4c$start, r4c$attemptStart);
                <span class="k">if</span> (r4c$delay &lt; <span class="n">0</span> || (r4c$attemptStart = r4c$retry.pause(r4c$delay, r4c$attempts, r4c$start)) == <span class="n">0L</span>) {
                    <span class="k">throw</span> r4c$e;
                }
            }
        }
    }
</span>
<span class="blk" data-layer="cb">    <span class="k">private</span> <span class="t">Receipt</span> r4c$circuitBreaker0(<span class="t">Order</span> p0) {
        <span class="k">final</span> <span class="t">CircuitBreakerPolicy</span> r4c$cb = <span class="k">this</span>.circuitBreaker0;
        <span class="k">final</span> <span class="k">long</span> r4c$token = r4c$cb.acquire();
        <span class="k">if</span> (r4c$token &lt; <span class="n">0</span>) {
            <span class="k">throw</span> r4c$cb.rejection();
        }
        <span class="k">final</span> <span class="k">long</span> r4c$started = r4c$cb.startTimer();
        <span class="k">try</span> {
            <span class="k">final</span> <span class="t">Receipt</span> r4c$result = <span class="k">this</span>.r4c$timeout0(p0);
            r4c$cb.onSuccess(r4c$token, r4c$started);
            <span class="k">return</span> r4c$result;
        } <span class="k">catch</span> (<span class="t">Throwable</span> r4c$e) {
            r4c$cb.onFailure(r4c$token, r4c$started, r4c$e);
            <span class="k">throw</span> r4c$e;
        }
    }
</span>
<span class="blk" data-layer="timeout">    <span class="k">private</span> <span class="t">Receipt</span> r4c$timeout0(<span class="t">Order</span> p0) {
        <span class="k">final</span> <span class="t">TimeoutPolicy</span> r4c$timeout = <span class="k">this</span>.timeout0;
        <span class="k">final</span> <span class="t">TimeoutPolicy.Scope</span> r4c$scope = r4c$timeout.enter();
        <span class="k">final</span> <span class="t">Receipt</span> r4c$result;
        <span class="k">try</span> {
            r4c$result = <span class="k">this</span>.delegate.charge(p0);
        } <span class="k">catch</span> (<span class="t">Throwable</span> r4c$e) {
            r4c$timeout.failed(r4c$scope, r4c$e);
            <span class="k">throw</span> r4c$e;
        }
        r4c$timeout.succeeded(r4c$scope);
        <span class="k">return</span> r4c$result;
    }
</span>}</pre>
          <p class="r4c-empty" hidden>Sem nenhuma política, o processador não escreve nada para esta interface.</p>
        </div>
        <p class="r4c-compile-note">Resumido: o arquivo real usa nomes totalmente qualificados.</p>
      </div>
    </div>
  </div>
</section>
<section class="install-band" aria-labelledby="r4c-install-h">
  <div class="wrap circuit" aria-hidden="true"><span>01</span>Instalação</div>
  <div class="wrap install-grid">
    <div>
      <h2 class="h2" id="r4c-install-h">Adicione ao seu build</h2>
      <p class="install-note">Versão 1.4.0 no Maven Central, estável desde a 1.0.0: dentro da 1.x ela continua <a href="/pt/reference/compatibility">compatível</a>. <code>resilience4cata-all</code> traz o core, as anotações e a configuração; o processador vai apenas no annotation processor path. <a href="/pt/start/installation">Guia de instalação</a></p>
    </div>
    <div class="r4c-install">
          <div class="r4c-install-head">
            <div role="tablist" aria-label="Ferramenta de build">
              <button role="tab" id="r4c-t-g" data-tab="gradle" aria-controls="r4c-p-g" aria-selected="true">Gradle</button>
              <button role="tab" id="r4c-t-k" data-tab="gradle (kotlin)" aria-controls="r4c-p-k" aria-selected="false" tabindex="-1">Gradle (Kotlin)</button>
              <button role="tab" id="r4c-t-m" data-tab="maven" aria-controls="r4c-p-m" aria-selected="false" tabindex="-1">Maven</button>
            </div>
            <button class="r4c-copy" type="button">Copiar</button>
          </div>
          <div role="tabpanel" id="r4c-p-g" aria-labelledby="r4c-t-g"><pre><span class="k">dependencies</span> {
    <span class="k">implementation</span> <span class="s">'dev.resilience4cata:resilience4cata-all:1.4.0'</span>
    <span class="k">annotationProcessor</span> <span class="s">'dev.resilience4cata:resilience4cata-processor:1.4.0'</span>
}</pre></div>
          <div role="tabpanel" id="r4c-p-k" aria-labelledby="r4c-t-k" hidden><pre><span class="k">dependencies</span> {
    implementation(<span class="s">"dev.resilience4cata:resilience4cata-all:1.4.0"</span>)
    annotationProcessor(<span class="s">"dev.resilience4cata:resilience4cata-processor:1.4.0"</span>)
}</pre></div>
          <div role="tabpanel" id="r4c-p-m" aria-labelledby="r4c-t-m" hidden><pre>&lt;<span class="k">dependency</span>&gt;
  &lt;<span class="k">groupId</span>&gt;dev.resilience4cata&lt;/<span class="k">groupId</span>&gt;
  &lt;<span class="k">artifactId</span>&gt;resilience4cata-all&lt;/<span class="k">artifactId</span>&gt;
  &lt;<span class="k">version</span>&gt;1.4.0&lt;/<span class="k">version</span>&gt;
&lt;/<span class="k">dependency</span>&gt;
<span></span>
<span class="c">&lt;!-- in the maven-compiler-plugin &lt;configuration&gt; --&gt;</span>
&lt;<span class="k">annotationProcessorPaths</span>&gt;
  &lt;<span class="k">path</span>&gt;
    &lt;<span class="k">groupId</span>&gt;dev.resilience4cata&lt;/<span class="k">groupId</span>&gt;
    &lt;<span class="k">artifactId</span>&gt;resilience4cata-processor&lt;/<span class="k">artifactId</span>&gt;
    &lt;<span class="k">version</span>&gt;1.4.0&lt;/<span class="k">version</span>&gt;
  &lt;/<span class="k">path</span>&gt;
&lt;/<span class="k">annotationProcessorPaths</span>&gt;</pre></div>
        </div>
  </div>
</section>
<section aria-labelledby="why">
  <div class="wrap circuit" aria-hidden="true"><span>02</span>Por quê</div>
  <div class="wrap">
    <h2 class="h2" id="why">A proteção é código que você pode ler</h2>
    <p class="lead">Resilience4j e MicroProfile envolvem suas chamadas em decorators ou proxies em tempo de execução. resilience4cata faz esse trabalho no compilador, então o que roda é Java comum.</p>
    <div class="why-grid">
      <div class="why">
        <h3>Entre nele com um debugger</h3>
        <p>O processador escreve <code>PaymentClient$Resilient</code> ao lado das suas próprias classes. Cada política são poucas linhas diretas em um método que você pode abrir, onde pode pôr um breakpoint e que pode ler em um stack trace.</p>
<pre>at HttpPaymentClient.charge
at PaymentClient$Resilient.r4c$timeout0
at PaymentClient$Resilient.r4c$circuitBreaker0
at PaymentClient$Resilient.charge
at CheckoutService.pay</pre>
      </div>
      <div class="why">
        <h3>Nada alocado quando chamadas síncronas têm sucesso</h3>
        <p>Chamadas síncronas que têm sucesso ou são rejeitadas alocam zero bytes. Um gate de alocação roda os benchmarks em cada pull request e quebra o build se isso mudar. Chamadas async alocam seus futures, e a primeira chamada com timeout de uma thread a registra uma vez: veja <a href="/pt/performance">Desempenho</a>.</p>
        <div class="gate" role="img" aria-label="Orçamentos de alocação: sucesso do retry, sucesso do circuit breaker e rejeição do bulkhead são todos 0 bytes por operação">
          <div><span>Retry, sucesso</span><span class="ok">0 B/op</span></div>
          <div><span>CircuitBreaker, sucesso</span><span class="ok">0 B/op</span></div>
          <div><span>Bulkhead, rejeitada</span><span class="ok">0 B/op</span></div>
        </div>
      </div>
      <div class="why">
        <h3>Erros quebram o build</h3>
        <p>Uma duração inválida, um fallback com a assinatura errada ou uma anotação em um método final é um erro de compilação com um código estável e uma correção, não uma surpresa em produção.</p>
<pre><span class="err">error:</span> [R4C-ATR-001] @Retry.delay = "2 seconds"
  is not a valid duration: … Use a number
  followed by ns, us, ms, s, m, h or d …
    @Retry(delay = "2 seconds")
    ^</pre>
        <p style="margin-top:12px"><a href="/pt/errors?id=r4c-atr-001">Todos os códigos de erro, com correção</a></p>
      </div>
    </div>
    <p class="why-more">Vindo do Resilience4j? <a href="/pt/migrate/from-resilience4j">Como seus registries, configs, decorators e anotações correspondem ao resilience4cata</a></p>
  </div>
</section>
<section id="benchmarks" aria-labelledby="bench-h">
  <div class="wrap circuit" aria-hidden="true"><span>03</span>Benchmarks</div>
  <div class="wrap bench">
    <div class="bench-meta">
      <h2 class="h2" id="bench-h">Medido, sempre</h2>
      <p class="lead">Cada número deste gráfico vem de uma execução JMH no repositório, contra Resilience4j com configuração equivalente. Onde não ganhamos, os resultados completos dizem.</p>
      <dl>
        <dt>Máquina</dt><dd>AWS c7g.4xlarge, 16 núcleos Graviton3</dd>
        <dt>JMH</dt><dd>6 forks × 5 × 1 s, <code>-prof gc</code></dd>
        <dt>Medido</dt><dd>1.4.0, pouco antes do lançamento (<code>3e20f0e</code>)</dd>
        <dt>Comparado com</dt><dd>Resilience4j 2.4.0</dd>
        <dt>Data</dt><dd>2026-12-10</dd>
      </dl>
      <p class="bench-score"><b>142 de 142</b> comparações ganhas na <a href="/pt/benchmarks?id=release-1-4-final">execução completa antes do lançamento da 1.4.0</a>, que também mostra o que ficou mais lento do que na 1.3.0.</p>
      <p class="bench-score"><b>26 a 40 % menos CPU</b> por requisição que as anotações do Resilience4j no Spring Boot, num <a href="/pt/benchmarks?id=http-load-test">teste de carga HTTP</a> em ARM, com um timeout na chamada e um downstream que responde em 2 ms. Com a API core do Resilience4j a diferença fica dentro do ruído entre execuções.</p>
      <a href="/pt/benchmarks?id=landing-threads">Métodos, todos os resultados e notas de equidade</a>
    </div>
    <figure class="r4c-chart">
      <figcaption class="legend">
        <span><i style="background:var(--series-r4c)"></i>resilience4cata 1.4.0</span>
        <span><i style="background:var(--series-r4j)"></i>Resilience4j 2.4.0</span>
      </figcaption>
      <div class="r4c-scaling">
        <div class="plot plot-main"><h3>Circuit breaker, toda chamada tem sucesso<small>Resilience4j no modo SYNCHRONIZED, um breaker compartilhado por todas as threads</small></h3>
          <svg viewBox="0 0 600 280" role="img" aria-label="Circuit breaker, toda chamada tem sucesso: resilience4cata 1.9 ns com 1 thread e 1.9 ns com 16; Resilience4j 89.7 ns e 3 429 ns."><line class="grid" x1="64" x2="480" y1="240.0" y2="240.0"/><text class="tick" x="56" y="243.5" text-anchor="end">1 ns</text><line class="grid" x1="64" x2="480" y1="195.2" y2="195.2"/><text class="tick" x="56" y="198.7" text-anchor="end">10 ns</text><line class="grid" x1="64" x2="480" y1="150.4" y2="150.4"/><text class="tick" x="56" y="153.9" text-anchor="end">100 ns</text><line class="grid" x1="64" x2="480" y1="105.6" y2="105.6"/><text class="tick" x="56" y="109.1" text-anchor="end">1 µs</text><line class="grid" x1="64" x2="480" y1="60.8" y2="60.8"/><text class="tick" x="56" y="64.3" text-anchor="end">10 µs</text><line class="grid" x1="64" x2="480" y1="16.0" y2="16.0"/><text class="tick" x="56" y="19.5" text-anchor="end">100 µs</text><text class="tick" x="64.0" y="262" text-anchor="middle">1</text><text class="tick" x="147.2" y="262" text-anchor="middle">4</text><text class="tick" x="258.1" y="262" text-anchor="middle">8</text><text class="tick" x="480.0" y="262" text-anchor="middle">16</text><polyline class="line r4j" points="64.0,152.5 147.2,108.2 258.1,94.5 480.0,81.6"/><circle class="dot r4j" cx="64.0" cy="152.5" r="4"/><circle class="dot r4j" cx="147.2" cy="108.2" r="4"/><circle class="dot r4j" cx="258.1" cy="94.5" r="4"/><circle class="dot r4j" cx="480.0" cy="81.6" r="4"/><text class="end r4j" x="492" y="86.1">3 429 ns</text><polyline class="line r4c" points="64.0,227.5 147.2,227.5 258.1,227.5 480.0,227.5"/><circle class="dot r4c" cx="64.0" cy="227.5" r="4"/><circle class="dot r4c" cx="147.2" cy="227.5" r="4"/><circle class="dot r4c" cx="258.1" cy="227.5" r="4"/><circle class="dot r4c" cx="480.0" cy="227.5" r="4"/><text class="end r4c" x="492" y="232.0">1.9 ns</text></svg>
          <p class="plot-x">threads</p><p class="plot-ratio">1&nbsp;789× mais rápido com 16 threads</p></div>
        <ul class="plot-list">
          <li><h3>Retry, a primeira tentativa tem sucesso</h3><span class="bars" role="img" aria-label="Retry, a primeira tentativa tem sucesso: resilience4cata 1.3 ns com 1 thread e 1.3 ns com 16; Resilience4j 22.9 ns e 23.0 ns."><span class="bar r4c"><i style="width:2.3%"></i><b>1.3 ns</b></span><span class="bar r4j"><i style="width:27.2%"></i><b>23.0 ns</b></span></span><span class="ratio">17× mais rápido com 16 threads</span></li>
          <li><h3>Timeout síncrono, a chamada termina a tempo<small>Resilience4j: TimeLimiter em um executor</small></h3><span class="bars" role="img" aria-label="Timeout síncrono, a chamada termina a tempo: resilience4cata 22.5 ns com 1 thread e 22.7 ns com 16; Resilience4j 9 009 ns e 15 627 ns."><span class="bar r4c"><i style="width:27.1%"></i><b>22.7 ns</b></span><span class="bar r4j"><i style="width:83.9%"></i><b>15 627 ns</b></span></span><span class="ratio">689× mais rápido com 16 threads</span></li>
          <li><h3>Bulkhead com vagas livres<small>um bulkhead compartilhado por todas as threads</small></h3><span class="bars" role="img" aria-label="Bulkhead com vagas livres: resilience4cata 17.3 ns com 1 thread e 1 051 ns com 16; Resilience4j 20.1 ns e 6 365 ns."><span class="bar r4c"><i style="width:60.4%"></i><b>1 051 ns</b></span><span class="bar r4j"><i style="width:76.1%"></i><b>6 365 ns</b></span></span><span class="ratio">6.1× mais rápido com 16 threads</span></li>
        </ul>
      </div>
      <p class="axis-note">Tempo por chamada em escala logarítmica; menor é melhor. Médias medidas apenas em ARM (Graviton3). O gráfico do breaker é o caso em que toda chamada tem sucesso; quando chamadas falham a diferença diminui (3.4× com quatro threads quando uma chamada em dez falha), veja <a href="/pt/performance">Desempenho</a>. Com uma chamada protegida que não sai do processo, o resilience4cata ficou dentro do ruído de um serviço sem resiliência, enquanto o Resilience4j custou de 54 a 103 % mais CPU por requisição (<a href="/pt/benchmarks?id=http-cheap-call">chamada protegida barata</a>).</p>
      <details><summary>Mostrar como tabela</summary>
        <div class="tablewrap"><table>
          <thead><tr><th>Cenário</th><th class="num">Threads</th><th class="num">resilience4cata</th><th class="num">Resilience4j</th><th class="num">Razão</th></tr></thead>
          <tbody>
            <tr><td>Retry, a primeira tentativa tem sucesso</td><td class="num">1</td><td class="num">1.3 ns, 0 B</td><td class="num">22.9 ns, 0 B</td><td class="num">18×</td></tr>
            <tr><td>Retry, a primeira tentativa tem sucesso</td><td class="num">4</td><td class="num">1.3 ns, 0 B</td><td class="num">22.9 ns, 0 B</td><td class="num">18×</td></tr>
            <tr><td>Retry, a primeira tentativa tem sucesso</td><td class="num">8</td><td class="num">1.3 ns, 0 B</td><td class="num">22.9 ns, 0 B</td><td class="num">17×</td></tr>
            <tr><td>Retry, a primeira tentativa tem sucesso</td><td class="num">16</td><td class="num">1.3 ns, 0 B</td><td class="num">23.0 ns, 0 B</td><td class="num">17×</td></tr>
            <tr><td>Circuit breaker, toda chamada tem sucesso</td><td class="num">1</td><td class="num">1.9 ns, 0 B</td><td class="num">89.7 ns, 0 B</td><td class="num">48×</td></tr>
            <tr><td>Circuit breaker, toda chamada tem sucesso</td><td class="num">4</td><td class="num">1.9 ns, 0 B</td><td class="num">872.7 ns, 2 B</td><td class="num">465×</td></tr>
            <tr><td>Circuit breaker, toda chamada tem sucesso</td><td class="num">8</td><td class="num">1.9 ns, 0 B</td><td class="num">1&nbsp;768.0 ns, 2 B</td><td class="num">936×</td></tr>
            <tr><td>Circuit breaker, toda chamada tem sucesso</td><td class="num">16</td><td class="num">1.9 ns, 0 B</td><td class="num">3&nbsp;428.7 ns, 2 B</td><td class="num">1&nbsp;789×</td></tr>
            <tr><td>Timeout síncrono, a chamada termina a tempo</td><td class="num">1</td><td class="num">22.5 ns, 0 B</td><td class="num">9&nbsp;008.7 ns, 196 B</td><td class="num">400×</td></tr>
            <tr><td>Timeout síncrono, a chamada termina a tempo</td><td class="num">4</td><td class="num">22.7 ns, 0 B</td><td class="num">6&nbsp;984.9 ns, 183 B</td><td class="num">308×</td></tr>
            <tr><td>Timeout síncrono, a chamada termina a tempo</td><td class="num">8</td><td class="num">22.7 ns, 0 B</td><td class="num">7&nbsp;343.3 ns, 178 B</td><td class="num">324×</td></tr>
            <tr><td>Timeout síncrono, a chamada termina a tempo</td><td class="num">16</td><td class="num">22.7 ns, 0 B</td><td class="num">15&nbsp;626.8 ns, 181 B</td><td class="num">689×</td></tr>
            <tr><td>Bulkhead com vagas livres</td><td class="num">1</td><td class="num">17.3 ns, 0 B</td><td class="num">20.1 ns, 0 B</td><td class="num">1.2×</td></tr>
            <tr><td>Bulkhead com vagas livres</td><td class="num">4</td><td class="num">199.5 ns, 0 B</td><td class="num">437.8 ns, 0 B</td><td class="num">2.2×</td></tr>
            <tr><td>Bulkhead com vagas livres</td><td class="num">8</td><td class="num">503.1 ns, 0 B</td><td class="num">1&nbsp;672.5 ns, 0 B</td><td class="num">3.3×</td></tr>
            <tr><td>Bulkhead com vagas livres</td><td class="num">16</td><td class="num">1&nbsp;051.3 ns, 0 B</td><td class="num">6&nbsp;365.0 ns, 0 B</td><td class="num">6.1×</td></tr>
          </tbody></table></div>
      </details>
    </figure>
  </div>
</section>
<section id="policies" aria-labelledby="pol-h">
  <div class="wrap circuit" aria-hidden="true"><span>04</span>Políticas</div>
  <div class="wrap">
    <h2 class="h2" id="pol-h">Oito políticas, uma anotação cada</h2>
    <p class="lead">Coloque-as em um método ou na interface inteira. Combine-as livremente: o processador as aninha em uma ordem bem escolhida, que <code>@PolicyOrder</code> pode mudar.</p>
    <div class="dir">
      <a class="row" href="/pt/policies/fallback"><span class="mark"><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 7h10"/><path d="M15.5 5.5l3 3"/><path d="M18.5 5.5l-3 3"/><path d="M7.5 7c0 6 3 10 8.5 10H21"/><path d="M18 14l3 3-3 3"/></svg></span><h3>@Fallback</h3><p>Devolve uma resposta útil quando todo o resto falhou, a partir de um método irmão ou de uma classe handler.</p><span class="attrs">value · method</span></a>
      <a class="row" href="/pt/policies/retry"><span class="mark"><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M20 12a8 8 0 1 1-2.34-5.66"/><path d="M20 4.5V8.5H16"/><circle cx="12" cy="12" r="1.4" fill="currentColor" stroke="none"/></svg></span><h3>@Retry</h3><p>Tenta de novo com backoff exponencial e jitter, dentro de um orçamento de tempo opcional.</p><span class="attrs">maxAttempts · delay · backoff · maxDuration</span></a>
      <a class="row" href="/pt/policies/hedge"><span class="mark"><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 8h13"/><path d="M13 5l3 3-3 3"/><path d="M8 16h13"/><path d="M18 13l3 3-3 3"/></svg></span><h3>@Hedge</h3><p>Inicia de novo a mesma chamada async idempotente quando ela está lenta, e fica com o primeiro sucesso.</p><span class="attrs">delay · maxAttempts · hedgeOn · budgetPercent</span></a>
      <a class="row" href="/pt/policies/circuit-breaker"><span class="mark"><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M2 16h4.5"/><circle cx="8" cy="16" r="1.6"/><path d="M9.2 15 L17 7.5"/><circle cx="16.5" cy="16" r="1.6"/><path d="M18 16h4"/></svg></span><h3>@CircuitBreaker</h3><p>Para de chamar uma dependência que continua falhando, depois deixa passar algumas chamadas de teste.</p><span class="attrs">failureRateThreshold · waitInOpen · halfOpenCalls</span></a>
      <a class="row" href="/pt/policies/rate-limiter"><span class="mark"><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 4h16l-5.5 6h-5z"/><path d="M12 10v1.5"/><circle cx="12" cy="15" r="1.3" fill="currentColor" stroke="none"/><circle cx="12" cy="20" r="1.3" fill="currentColor" stroke="none"/></svg></span><h3>@RateLimiter</h3><p>Admite um número fixo de chamadas por período, rejeitando ou esperando pelas demais.</p><span class="attrs">permits · period · maxWait</span></a>
      <a class="row" href="/pt/policies/adaptive-limit"><span class="mark"><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 17a8 8 0 1 1 16 0"/><path d="M12 17l4-5"/><circle cx="12" cy="17" r="1.4" fill="currentColor" stroke="none"/></svg></span><h3>@AdaptiveLimit</h3><p>Limita as chamadas concorrentes com um limite que se encontra sozinho: sobe enquanto a latência se mantém, desce quando ela aumenta.</p><span class="attrs">algorithm · minLimit · maxLimit</span></a>
      <a class="row" href="/pt/policies/timeout"><span class="mark"><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="13.5" r="7"/><path d="M12 13.5V9.5"/><path d="M10 3h4"/><path d="M12 3v3.5"/><path d="M18.2 6.8l1.4-1.4"/></svg></span><h3>@Timeout</h3><p>Interrompe uma chamada que passa do seu orçamento, na própria thread de quem chama.</p><span class="attrs">value</span></a>
      <a class="row" href="/pt/policies/bulkhead"><span class="mark"><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 8h18l-1.8 8.4a2 2 0 0 1-2 1.6H6.8a2 2 0 0 1-2-1.6z"/><path d="M9 8v10"/><path d="M15 8v10"/><path d="M12 8V4.5"/></svg></span><h3>@Bulkhead</h3><p>Limita quantas chamadas rodam ao mesmo tempo, para que uma dependência lenta não tome todas as threads.</p><span class="attrs">maxConcurrent · maxWait</span></a>
    </div>
    <p class="order">Ordem, da mais externa para dentro: Fallback, Retry ou Hedge, CircuitBreaker, RateLimiter, AdaptiveLimit, Timeout, Bulkhead, e então o seu método. <a href="/pt/policies/">Como se combinam</a></p>
  </div>
</section>
<section id="frameworks" aria-labelledby="fw-h">
  <div class="wrap circuit" aria-hidden="true"><span>05</span>Frameworks</div>
  <div class="wrap">
    <h2 class="h2" id="fw-h">Spring Boot, Micronaut, Quarkus</h2>
    <p class="lead">Uma integração para cada um, sem proxies, aspectos ou interceptors: um bean protegido é a classe que o processador gerou, então uma chamada custa o mesmo que sem o framework. Cada uma também é compilada e testada como imagem nativa do GraalVM.</p>
    <div class="dir">
      <a class="row fw" href="/pt/guides/spring"><span class="mark"><span class="r4c-fw__lever" aria-hidden="true"></span></span><h3>Spring Boot</h3><p>Uma auto-configuração: beans anotados, o registry a partir do <code>application.yml</code>, e o health indicator, o endpoint e as métricas do Actuator.</p><span class="attrs"><span>Spring Boot 4.1+</span><span>3.5 com resilience4cata-spring-boot3</span></span></a>
      <a class="row fw" href="/pt/guides/micronaut"><span class="mark"><span class="r4c-fw__lever" aria-hidden="true"></span></span><h3>Micronaut</h3><p>Beans anotados, o registry a partir do <code>application.yml</code>, e o health indicator, o endpoint e as métricas do módulo de management.</p><span class="attrs"><span>Micronaut 5.2+ com Java 25</span><span>4.10 com resilience4cata-micronaut4</span></span></a>
      <a class="row fw" href="/pt/guides/quarkus"><span class="mark"><span class="r4c-fw__lever" aria-hidden="true"></span></span><h3>Quarkus</h3><p>Uma extensão do Quarkus: beans anotados, o registry a partir do <code>application.properties</code>, SmallRye Health, Micrometer ou OpenTelemetry, e um card na Dev UI.</p><span class="attrs"><span>Quarkus 3.40+ e 4</span></span></a>
    </div>
  </div>
</section>
<section aria-labelledby="qs-h">
  <div class="wrap circuit" aria-hidden="true"><span>06</span>Início rápido</div>
  <div class="wrap">
    <h2 class="h2" id="qs-h">Da dependência à primeira chamada protegida</h2>
    <ol class="steps">
      <li><h3>Adicione o processador</h3><p>Core em tempo de execução, anotações só na compilação, o processador no annotation processor path.</p>
<pre><span class="k">annotationProcessor</span> <span class="s">'dev.resilience4cata:</span>
<span class="s">    resilience4cata-processor'</span></pre></li>
      <li><h3>Anote uma interface</h3><p>Durações são strings como <code>"200ms"</code>, verificadas ao compilar.</p>
<pre><span class="a">@Retry</span>(maxAttempts = <span class="n">3</span>)
<span class="a">@Timeout</span>(<span class="s">"2s"</span>)
<span class="t">Receipt</span> charge(<span class="t">Order</span> order);</pre></li>
      <li><h3>Envolva sua implementação</h3><p>Um registry por aplicação compartilha o estado de breakers e limiters por nome.</p>
<pre><span class="t">Resilient</span>.of(<span class="t">PaymentClient</span>.<span class="k">class</span>,
    <span class="k">new</span> <span class="t">HttpPaymentClient</span>(), registry);</pre></li>
    </ol>
    <div class="cta-row">
      <a class="btn btn-primary" href="/pt/start/quickstart">Seguir o início rápido</a>
      <a class="btn btn-quiet" href="/pt/start/how-it-works">Como funciona</a>
    </div>
  </div>
</section>
<div class="foot-wrap">
  <div class="wrap foot">
    <div>
      <a class="r4c-brand" href="/pt/"><svg viewBox="0 0 40 40" aria-hidden="true"><rect width="40" height="40" rx="9" fill="#F2B500"/><g fill="none" stroke="#1A1F24" stroke-width="3.2" stroke-linecap="round"><path d="M4 27h7"/><path d="M13.6 25.4 L27 13"/><path d="M31 27h5"/></g><circle cx="13" cy="27" r="2.6" fill="#1A1F24"/><circle cx="29" cy="27" r="2.6" fill="none" stroke="#1A1F24" stroke-width="2.4"/></svg><span>resilience<b>4cata</b></span></a>
      <p>Resiliência baseada em anotações para Java 21+ puro. Licença Apache 2.0.</p>
      <span class="coord">dev.resilience4cata:resilience4cata-bom:1.4.0</span>
    </div>
    <div><h4>Aprender</h4><ul><li><a href="/pt/start/installation">Instalação</a></li><li><a href="/pt/start/quickstart">Início rápido</a></li><li><a href="/pt/start/how-it-works">Como funciona</a></li><li><a href="/pt/guides/testing">Testes com ManualClock</a></li></ul></div>
    <div><h4>Referência</h4><ul><li><a href="/pt/errors">Códigos de erro</a></li><li><a href="/pt/reference/configuration">Chaves de configuração</a></li><li><a href="/pt/performance">Desempenho</a></li><li><a href="https://javadoc.io/doc/dev.resilience4cata">Javadoc</a></li></ul></div>
    <div><h4>Projeto</h4><ul><li><a href="https://github.com/fabiangftech/resilience4cata">GitHub</a></li><li><a href="https://central.sonatype.com/namespace/dev.resilience4cata">Maven Central</a></li><li><a href="https://github.com/fabiangftech/resilience4cata/releases">Versões</a></li><li><a href="https://www.apache.org/licenses/LICENSE-2.0">Licença Apache 2.0</a></li><li><a href="/en/" lang="en" hreflang="en">Documentation in English</a></li><li><a href="/es/" lang="es" hreflang="es">Documentación en español</a></li><li><a href="/zh/" lang="zh-CN" hreflang="zh-CN">中文文档</a></li></ul></div>
  </div>
</div>
</div>
