import {css, html, LitElement} from 'lit';
import {JsonRpc} from 'jsonrpc';
import '@vaadin/grid';
import {columnBodyRenderer} from '@vaadin/grid/lit.js';

/**
 * resilience4cata's Dev UI events page: the last events of every policy instance, newest first, refreshed every two
 * seconds while the page is visible. Kept only with quarkus.resilience4cata.events.buffer-size above 0.
 */
export class QwcResilience4cataEvents extends LitElement {
    jsonRpc = new JsonRpc(this);

    static styles = css`
      :host {
        display: flex;
        flex-direction: column;
        gap: 1em;
        padding: 0 1em 1em 1em;
      }
      vaadin-grid {
        height: auto;
      }
      .note, .empty {
        color: var(--lumo-secondary-text-color);
        font-size: var(--lumo-font-size-s);
      }
      .failure {
        color: var(--lumo-error-text-color);
      }
    `;

    static properties = {
        _history: {state: true},
        _error: {state: true}
    };

    /** The keys every event has; the others are its details. */
    static COMMON = ['id', 'type', 'time', 'failure'];

    connectedCallback() {
        super.connectedCallback();
        this._refresh();
        this._timer = setInterval(() => {
            if (document.visibilityState === 'visible') {
                this._refresh();
            }
        }, 2000);
    }

    disconnectedCallback() {
        clearInterval(this._timer);
        super.disconnectedCallback();
    }

    _refresh() {
        this.jsonRpc.getEvents()
            .then(response => { this._history = response.result; this._error = undefined; })
            .catch(error => { this._error = error; });
    }

    render() {
        if (this._error && !this._history) {
            return html`<span>Could not read the events: ${this._error}</span>`;
        }
        if (!this._history) {
            return html`<span>Loading resilience4cata events...</span>`;
        }
        if (!this._history.enabled) {
            return html`<span class="note">No history is kept. Set
                <code>quarkus.resilience4cata.events.buffer-size</code> to the number of events to keep per
                instance, for example <code>%dev.quarkus.resilience4cata.events.buffer-size=50</code>.</span>`;
        }
        const events = [...this._history.events].reverse();
        return html`
            <span class="note">The last ${this._history.bufferSize} events of each instance, newest first.
                Refreshed every 2 s.</span>
            ${events.length === 0
                ? html`<span class="empty">No event yet.</span>`
                : html`
                    <vaadin-grid .items="${events}" theme="no-border row-stripes" all-rows-visible>
                        <vaadin-grid-column header="Time" auto-width resizable
                            ${columnBodyRenderer(e => html`${e.time}`, [])}></vaadin-grid-column>
                        <vaadin-grid-column header="Instance" auto-width resizable
                            ${columnBodyRenderer(e => html`<code>${e.id}</code>`, [])}></vaadin-grid-column>
                        <vaadin-grid-column header="Event" auto-width resizable
                            ${columnBodyRenderer(e => html`${e.type}`, [])}></vaadin-grid-column>
                        <vaadin-grid-column header="Details" auto-width resizable
                            ${columnBodyRenderer(e => this._details(e), [])}></vaadin-grid-column>
                        <vaadin-grid-column header="Failure" auto-width resizable
                            ${columnBodyRenderer(e => this._failure(e.failure), [])}></vaadin-grid-column>
                    </vaadin-grid>`}
        `;
    }

    _details(event) {
        const details = Object.entries(event)
            .filter(([key]) => !QwcResilience4cataEvents.COMMON.includes(key))
            .map(([key, value]) => `${key}: ${value}`);
        return html`${details.join(', ')}`;
    }

    _failure(failure) {
        return failure
            ? html`<span class="failure">${failure.type}${failure.message ? html`: ${failure.message}` : ''}</span>`
            : html`<span class="empty">—</span>`;
    }
}
customElements.define('qwc-resilience4cata-events', QwcResilience4cataEvents);
