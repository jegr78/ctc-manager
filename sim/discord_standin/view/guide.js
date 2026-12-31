"use strict";

const params = new URLSearchParams(location.search);
const me = params.get("as");
let current = params.get("channel");
let state = null;
let lastState = "";
let modalSource = null;
let openSelect = null;

const byTest = id => document.querySelector(`[data-testid="${id}"]`);

function el(tag, attributes = {}, ...children) {
    const node = document.createElement(tag);
    for (const [key, value] of Object.entries(attributes)) node.setAttribute(key, value);
    node.append(...children.filter(child => child !== null && child !== undefined));
    return node;
}

async function call(path, body) {
    const response = await fetch(path, body === undefined ? {} : {
        method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify(body)});
    const payload = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(payload.message || response.statusText);
    return payload;
}

async function interact(request) {
    window.guideBusy++;
    byTest("command-error").textContent = "";
    try {
        const reply = await call("/sim/view/interact", {as: me, channelId: current, ...request});
        if (reply.type === "modal") openModal(reply, request.sourceMessageId);
    } catch (failure) {
        byTest("command-error").textContent = failure.message;
    }
    await render(true).finally(() => window.guideBusy--);
}

const DAY = 86400;
const UNITS = [["year", 365 * DAY], ["month", 30 * DAY], ["day", DAY], ["hour", 3600], ["minute", 60], ["second", 1]];

function stamp(epoch, style) {
    const date = new Date(epoch * 1000);
    if (style === "R") {
        const seconds = epoch - Date.parse(state.now) / 1000;
        const [unit, size] = UNITS.find(([, length]) => Math.abs(seconds) >= length) || UNITS.at(-1);
        return new Intl.RelativeTimeFormat("en", {numeric: "auto"}).format(Math.round(seconds / size), unit);
    }
    const formats = {
        t: {timeStyle: "short"}, T: {timeStyle: "medium"}, d: {dateStyle: "short"}, D: {dateStyle: "long"},
        f: {dateStyle: "long", timeStyle: "short"}, F: {dateStyle: "full", timeStyle: "short"}};
    return new Intl.DateTimeFormat("en-GB", formats[style] || formats.f).format(date);
}

const MARKS = /<t:(\d+)(?::([tTdDfFR]))?>|<@!?(\d+)>|\*\*([^*]+)\*\*|\|\|([^|]+)\|\||`([^`]+)`|\\([\\*_~`|>.#()\[\]-])|(https?:\/\/[^\s<>]+)/g;

function inline(text) {
    const parts = [];
    let end = 0;
    for (const match of text.matchAll(MARKS)) {
        parts.push(text.slice(end, match.index));
        end = match.index + match[0].length;
        const [, epoch, style, member, bold, spoiler, code, escaped, link] = match;
        if (epoch) parts.push(el("span", {class: "stamp"}, stamp(Number(epoch), style)));
        else if (member) parts.push(el("span", {class: "mention"}, "@" + (state.members.find(m => m.id === member)?.username || "unknown-user")));
        else if (bold) parts.push(el("strong", {}, ...inline(bold)));
        else if (spoiler) parts.push(el("span", {class: "spoiler"}, spoiler));
        else if (code) parts.push(el("code", {}, code));
        else if (escaped) parts.push(escaped);
        else parts.push(el("a", {href: link}, link));
    }
    parts.push(text.slice(end));
    return parts;
}

function markup(text) {
    return text.split("\n").flatMap((line, index) => [index ? "\n" : "",
        ...(line.startsWith("-# ") ? [el("small", {}, ...inline(line.slice(3)))] : line.startsWith("- ") ? ["• ", ...inline(line.slice(2))] : inline(line))]);
}

function avatar(author) {
    const member = state.members.find(m => m.id === author.id);
    if (author.bot || !member) return el("span", {class: "avatar"}, el("img", {src: "/view/ctc-logo.png", alt: ""}));
    const node = el("span", {class: "avatar"}, author.username.split(" ").at(-1)[0]);
    node.style.background = member.color;
    return node;
}

function renderChannels() {
    const children = parent => state.channels.filter(c => (c.parent_id || null) === parent);
    const entry = channel => {
        const thread = [10, 11, 12].includes(channel.type);
        const locked = (channel.permission_overwrites || []).some(o => o.id === state.guild.id && Number(o.deny) & 1024);
        const button = el("button", {type: "button", "data-testid": "channel-" + channel.name, "data-channel-id": channel.id,
            "aria-current": String(channel.id === current)}, el("span", {}, thread ? "↳" : channel.type === 15 ? "≡" : "#"), el("div", {class: "name"}, channel.name), locked && !thread ? el("i", {class: "icon lock"}) : null);
        button.addEventListener("click", () => { current = channel.id; render(true); });
        return [el("li", {class: thread ? "thread" : ""}, button), ...children(channel.id).flatMap(entry)];
    };
    byTest("channel-list").replaceChildren(...children(null).flatMap(channel => channel.type !== 4 ? entry(channel)
        : children(channel.id).length ? [el("li", {class: "category"}, channel.name), ...children(channel.id).flatMap(entry)] : []));
}

function select(options) {
    const {id, placeholder, label = placeholder, choices, max, onChange, inModal} = options;
    const root = el("div", {class: "select"});
    const several = max > 1;
    let chosen = choices.filter(c => c.selected).map(c => c.value);
    const box = el("button", {type: "button", class: "select-box", "data-testid": "select-" + id, "aria-label": label, "aria-expanded": "false"});
    const draw = () => box.replaceChildren(...(chosen.length === 0 ? [el("span", {class: "placeholder"}, placeholder)]
        : choices.filter(c => chosen.includes(c.value)).map(c => el("span", {class: several ? "chip" : ""}, c.label))));
    let list = null;
    let before = "";
    const close = () => {
        if (!list) return;
        list.remove();
        list = null;
        openSelect = null;
        box.setAttribute("aria-expanded", "false");
        byTest("modal").querySelector(".modal-fields").classList.remove("open");
        if (several && String(chosen) !== before) onChange(chosen);
    };
    const open = () => {
        openSelect?.close();
        before = String(chosen);
        const area = box.getBoundingClientRect();
        list = el("div", {class: "options " + (innerHeight - area.bottom > 290 || area.top < 290 ? "below" : "above"), role: "listbox"},
            ...choices.map(choice => {
                const option = el("div", {role: "option", "data-testid": "option-" + choice.value, "aria-selected": String(chosen.includes(choice.value))},
                    el("span", {}, choice.label, choice.description ? el("small", {}, choice.description) : null), several ? el("span", {class: "tick"}) : null);
                option.addEventListener("click", () => {
                    if (!several) {
                        chosen = [choice.value];
                        draw();
                        close();
                        onChange(chosen);
                        return;
                    }
                    if (chosen.includes(choice.value)) chosen = chosen.filter(v => v !== choice.value);
                    else if (chosen.length < max) chosen = choices.map(c => c.value).filter(v => v === choice.value || chosen.includes(v));
                    option.setAttribute("aria-selected", String(chosen.includes(choice.value)));
                    draw();
                });
                return option;
            }));
        root.append(list);
        if (inModal) byTest("modal").querySelector(".modal-fields").classList.add("open");
        box.setAttribute("aria-expanded", "true");
        openSelect = {root, close};
    };
    box.addEventListener("click", () => list ? close() : open());
    draw();
    root.append(box);
    root.values = () => chosen;
    return root;
}

function renderRow(message, row) {
    return el("div", {class: "row"}, ...row.components.map(component => {
        if (component.type === 2) {
            const button = el("button", {type: "button", "data-testid": "component-" + component.custom_id}, component.label);
            button.addEventListener("click", () => interact({kind: "BUTTON", action: component.custom_id, values: {}, sourceMessageId: message.id}));
            return button;
        }
        return select({id: component.custom_id, placeholder: component.placeholder || "Make a selection", max: component.max_values || 1,
            choices: component.options.map(o => ({label: o.label, value: o.value, description: o.description, selected: o.default})),
            onChange: values => values.length && interact({kind: "SELECT", action: component.custom_id, values: {selection: values}, sourceMessageId: message.id})});
    }));
}

function renderEmbed(embed) {
    return el("div", {class: "embed", "data-testid": "embed"}, el("div", {class: "title"}, embed.title),
        embed.description ? el("div", {class: "content"}, ...markup(embed.description)) : null,
        ...(embed.fields || []).map(f => el("div", {}, el("div", {class: "field-name"}, f.name), el("div", {class: "content"}, ...markup(f.value)))),
        embed.footer?.text ? el("div", {class: "footer"}, embed.footer.text) : null);
}

function renderMessage(message) {
    const images = (message.attachments || []).filter(a => (a.content_type || "").startsWith("image/"));
    const today = message.timestamp && message.timestamp.slice(0, 10) === state.now.slice(0, 10);
    const thread = state.channels.find(c => c.id === message.thread?.id);
    return el("li", {class: "message" + (message.ephemeral_for ? " private" : ""), "data-testid": "message", "data-message-id": message.id},
        avatar(message.author),
        el("div", {}, el("span", {class: "author"}, message.author.username), message.author.bot ? el("span", {class: "app-label"}, "APP") : null,
            el("time", {class: "sent"}, stamp(Date.parse(message.timestamp) / 1000, today ? "t" : "f"))),
        message.content ? el("div", {class: "content"}, ...markup(message.content)) : null,
        ...(message.embeds || []).map(renderEmbed),
        images.length ? el("div", {class: "attachments"}, ...images.map(a => el("img", {src: new URL(a.url).pathname, alt: a.filename}))) : null,
        ...(message.components || []).map(row => renderRow(message, row)),
        thread ? el("div", {class: "thread-link"}, thread.name) : null,
        message.ephemeral_for ? el("div", {class: "note"}, el("i", {class: "icon eye"}), "Only you can see this") : null);
}

function renderCommands() {
    const text = byTest("command-input").value;
    const box = byTest("command-hints");
    const found = text.startsWith("/") ? state.commands.filter(c => c.name.startsWith(text.slice(1).split(" ")[0])) : [];
    const bot = state.members.find(m => m.bot).username;
    box.hidden = found.length === 0;
    box.replaceChildren(el("h4", {}, bot), ...found.map(command => {
        const option = el("div", {class: "command", "data-testid": "command-option-" + command.name}, el("img", {src: "/view/ctc-logo.png", alt: ""}),
            el("span", {}, el("b", {}, "/" + command.name), el("small", {}, command.description || "")), el("small", {}, bot));
        option.addEventListener("click", () => { byTest("command-input").value = "/" + command.name; byTest("command-input").focus(); renderCommands(); });
        return option;
    }));
}

function openModal(modal, sourceMessageId) {
    byTest("modal-title").textContent = modal.title;
    byTest("modal").querySelector(".modal-fields").replaceChildren(...modal.fields.flatMap(field => {
        const optional = field.type === "select" ? field.minValues === 0 : !field.required;
        const mark = optional ? null : el("span", {class: "required"}, " *");
        if (field.type === "select") {
            const node = select({id: field.id, label: field.label, placeholder: "Make a selection", max: field.maxValues || 1, inModal: true, onChange: () => {},
                choices: field.options.map(o => ({label: o.label, value: o.value, selected: o.defaultSelected}))});
            node.dataset.fieldId = field.id;
            return [el("div", {class: "label"}, field.label, mark), node];
        }
        const id = "field-" + field.id;
        const input = el(field.paragraph ? "textarea" : "input", {id, "data-testid": id, "data-field-id": field.id, autocomplete: "off"});
        input.value = field.value || "";
        if (field.maxLength) input.maxLength = field.maxLength;
        input.required = Boolean(field.required);
        return [el("label", {for: id}, field.label, mark), input];
    }));
    modalSource = {id: modal.id, sourceMessageId};
    byTest("modal").hidden = false;
}

/** A thread that began with a message shows that message first; its ID is the thread's. */
function shownMessages(channel) {
    const own = state.messages[current] || [];
    const starter = (state.messages[channel?.parent_id] || []).find(m => m.id === current);
    return starter ? [{...starter, thread: null}, ...own] : own;
}

async function render(force) {
    state = await call("/sim/view/state?now=1&as=" + encodeURIComponent(me));
    if (!current) current = state.channels.find(c => c.type === 0).id;
    const snapshot = JSON.stringify({...state, now: null}) + current;
    if (!force && (snapshot === lastState || openSelect)) return;
    lastState = snapshot;
    const mine = state.members.find(m => m.id === me);
    const channel = state.channels.find(c => c.id === current);
    byTest("guild-name").textContent = state.guild.name;
    byTest("member-name").textContent = mine.username;
    const own = document.querySelector("[data-me-avatar]");
    own.textContent = mine.username.split(" ").at(-1)[0];
    own.style.background = mine.color;
    document.querySelector("[data-hash]").textContent = [10, 11, 12].includes(channel?.type) ? "↳" : "#";
    byTest("channel-title").textContent = channel?.name || "";
    byTest("command-input").placeholder = channel ? "Message #" + channel.name : "";
    renderChannels();
    const list = byTest("messages");
    list.replaceChildren(...shownMessages(channel).map(renderMessage));
    await Promise.all([...list.querySelectorAll("img")].map(image => image.decode().catch(() => {})));
    const last = list.lastElementChild;
    const tall = last && last.offsetHeight > list.clientHeight;
    list.scrollTop = tall ? last.offsetTop - list.offsetTop : list.scrollHeight;
    renderCommands();
}

document.addEventListener("click", event => {
    if (openSelect && !openSelect.root.contains(event.target)) openSelect.close();
});
byTest("command-input").addEventListener("input", renderCommands);
byTest("command-form").addEventListener("submit", event => {
    event.preventDefault();
    const input = byTest("command-input");
    let text = input.value.trim();
    if (!text) return;
    const hit = state.commands.filter(c => text.startsWith("/") && !text.includes(" ") && c.name.startsWith(text.slice(1)));
    if (hit.length === 1) text = "/" + hit[0].name;
    input.value = "";
    renderCommands();
    interact({kind: "COMMAND", text});
});
byTest("modal-cancel").addEventListener("click", () => { byTest("modal").hidden = true; });
byTest("modal-form").addEventListener("submit", event => {
    event.preventDefault();
    const values = {};
    for (const field of byTest("modal").querySelectorAll("[data-field-id]")) values[field.dataset.fieldId] = field.values ? field.values() : [field.value];
    byTest("modal").hidden = true;
    interact({kind: "MODAL", action: modalSource.id, values, sourceMessageId: modalSource.sourceMessageId});
});

window.guideBusy = 0;
window.guideRender = () => render(true);
render(true).then(() => { window.guideReady = true; });
setInterval(() => render(false).catch(() => {}), 500);
