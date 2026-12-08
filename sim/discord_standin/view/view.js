"use strict";

const params = new URLSearchParams(location.search);
const me = params.get("as");
let current = params.get("channel");
let lastState = "";
let modalSource = null;

function el(tag, attributes = {}, text) {
    const node = document.createElement(tag);
    for (const [key, value] of Object.entries(attributes)) node.setAttribute(key, value);
    if (text !== undefined && text !== null) node.textContent = text;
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
    const error = document.querySelector("[data-testid=command-error]");
    error.textContent = "";
    try {
        const reply = await call("/sim/view/interact", Object.assign({as: me, channelId: current}, request));
        if (reply.type === "modal") openModal(reply, request.sourceMessageId);
        await refresh(true);
    } catch (failure) {
        error.textContent = failure.message;
    }
}

function renderChannels(state) {
    const list = document.querySelector("[data-testid=channel-list]");
    list.replaceChildren();
    const byParent = {};
    for (const channel of state.channels) (byParent[channel.parent_id || ""] ||= []).push(channel);
    const entry = channel => {
        const item = el("li", {class: [10, 11, 12].includes(channel.type) ? "thread" : ""});
        const button = el("button", {type: "button", "data-testid": "channel-" + channel.name, "data-channel-id": channel.id},
            (channel.type === 15 ? "🗂 " : "# ") + channel.name);
        if (channel.id === current) button.setAttribute("aria-current", "true");
        button.addEventListener("click", () => { current = channel.id; refresh(true); });
        item.append(button);
        list.append(item);
        for (const child of byParent[channel.id] || []) if (child.type !== 4) entry(child);
    };
    for (const channel of byParent[""] || []) {
        if (channel.type === 4) {
            list.append(el("li", {class: "category"}, channel.name));
            for (const child of byParent[channel.id] || []) entry(child);
        } else {
            entry(channel);
        }
    }
}

function renderEmbed(embed) {
    const box = el("div", {class: "embed", "data-testid": "embed"});
    box.append(el("div", {class: "title"}, embed.title));
    if (embed.description) box.append(el("div", {class: "description"}, embed.description));
    for (const field of embed.fields || []) {
        const row = el("div", {class: "field"});
        row.append(el("div", {class: "field-name"}, field.name), el("div", {class: "field-value"}, field.value));
        box.append(row);
    }
    if (embed.footer && embed.footer.text) box.append(el("div", {class: "footer"}, embed.footer.text));
    return box;
}

function renderComponents(message) {
    const box = el("div", {class: "components"});
    for (const row of message.components || []) {
        for (const component of row.components || []) {
            if (component.type === 2) {
                const button = el("button", {type: "button", "data-testid": "component-" + component.custom_id},
                    component.label);
                button.addEventListener("click", () => interact({kind: "BUTTON", action: component.custom_id,
                    values: {}, sourceMessageId: message.id}));
                box.append(button);
            } else if (component.type === 3) {
                const select = el("select", {"data-testid": "component-" + component.custom_id,
                    "aria-label": component.placeholder || component.custom_id});
                if ((component.max_values || 1) > 1) select.multiple = true;
                else select.append(el("option", {value: ""}, component.placeholder || "Choose"));
                for (const option of component.options) {
                    const node = el("option", {value: option.value}, option.label);
                    if (option.default) node.selected = true;
                    select.append(node);
                }
                select.addEventListener("change", () => {
                    const values = Array.from(select.selectedOptions).map(o => o.value).filter(v => v !== "");
                    if (values.length) interact({kind: "SELECT", action: component.custom_id,
                        values: {selection: values}, sourceMessageId: message.id});
                });
                box.append(select);
            }
        }
    }
    return box;
}

function atEnd(list) {
    return list.scrollHeight - list.scrollTop - list.clientHeight <= 1;
}

function renderMessages(state) {
    const list = document.querySelector("[data-testid=messages]");
    const channel = state.channels.find(c => c.id === current);
    document.querySelector("[data-testid=channel-title]").textContent = channel ? channel.name : "";
    const stick = list.dataset.channel !== current || atEnd(list);
    list.dataset.channel = current;
    list.replaceChildren();
    for (const message of (state.messages[current] || [])) {
        const item = el("li", {class: "message", "data-testid": "message", "data-message-id": message.id});
        item.append(el("span", {class: "author"}, message.author.username));
        if (message.ephemeral_for) item.append(el("span", {class: "ephemeral"}, "Only you can see this"));
        if (message.content) item.append(el("div", {class: "content"}, message.content));
        for (const embed of message.embeds || []) item.append(renderEmbed(embed));
        for (const attachment of message.attachments || []) {
            const box = el("div", {class: "attachment"});
            if ((attachment.content_type || "").startsWith("image/")) {
                box.append(el("img", {src: new URL(attachment.url).pathname, alt: attachment.filename}));
            } else {
                box.append(el("a", {href: new URL(attachment.url).pathname}, attachment.filename));
            }
            item.append(box);
        }
        item.append(renderComponents(message));
        list.append(item);
    }
    if (!stick) return;
    list.scrollTop = list.scrollHeight;
    for (const image of list.querySelectorAll("img")) {
        if (!image.complete) image.addEventListener("load", () => { list.scrollTop = list.scrollHeight; }, {once: true});
    }
}

function renderCommands(state) {
    const hints = document.querySelector("[data-testid=command-hints]");
    hints.replaceChildren(...state.commands.map(c => el("li", {}, "/" + c.name + " " + (c.description || ""))));
}

function openModal(modal, sourceMessageId) {
    const dialog = document.querySelector("[data-testid=modal]");
    document.querySelector("[data-testid=modal-title]").textContent = modal.title;
    const fields = dialog.querySelector(".modal-fields");
    fields.replaceChildren();
    for (const field of modal.fields) {
        const id = "field-" + field.id;
        fields.append(el("label", {for: id}, field.label));
        let input;
        if (field.type === "select") {
            input = el("select", {id, "data-testid": id});
            if ((field.maxValues || 1) > 1) input.multiple = true;
            for (const option of field.options) {
                const node = el("option", {value: option.value}, option.label);
                if (option.defaultSelected) node.selected = true;
                input.append(node);
            }
        } else {
            input = el(field.paragraph ? "textarea" : "input", {id, "data-testid": id});
            if (field.value) input.value = field.value;
            if (field.maxLength) input.maxLength = field.maxLength;
            if (field.required) input.required = true;
        }
        input.dataset.fieldId = field.id;
        input.dataset.fieldType = field.type;
        fields.append(input);
    }
    modalSource = {id: modal.id, sourceMessageId};
    dialog.showModal();
}

document.querySelector("[data-testid=modal-form]").addEventListener("submit", event => {
    const dialog = document.querySelector("[data-testid=modal]");
    if (event.submitter && event.submitter.value === "cancel") return;
    const values = {};
    for (const input of dialog.querySelectorAll("[data-field-id]")) {
        values[input.dataset.fieldId] = input.dataset.fieldType === "select"
            ? Array.from(input.selectedOptions).map(o => o.value) : [input.value];
    }
    const source = modalSource;
    modalSource = null;
    interact({kind: "MODAL", action: source.id, values, sourceMessageId: source.sourceMessageId});
});

document.querySelector("[data-testid=command-form]").addEventListener("submit", event => {
    event.preventDefault();
    const input = document.querySelector("[data-testid=command-input]");
    const text = input.value.trim();
    if (!text) return;
    input.value = "";
    interact({kind: "COMMAND", text});
});

document.querySelector("[data-testid=webhook-create]").addEventListener("click", async () => {
    const hook = await call("/sim/view/webhook", {as: me, channelId: current});
    const output = document.querySelector("[data-testid=webhook-url]");
    output.value = hook.url;
    output.classList.remove("hidden");
});

async function refresh(force) {
    const state = await call("/sim/view/state?as=" + encodeURIComponent(me));
    if (!current && state.channels.length) current = state.channels.find(c => c.type !== 4).id;
    const snapshot = JSON.stringify(state) + current;
    if (!force && snapshot === lastState) return;
    if (!force && document.activeElement && document.activeElement.closest(".components")) return;
    lastState = snapshot;
    document.querySelector("[data-testid=guild-name]").textContent = state.guild.name;
    document.querySelector("[data-testid=me]").textContent = state.me.username;
    document.querySelector("[data-testid=webhook-create]").classList.toggle("hidden", !state.me.admin);
    renderChannels(state);
    renderMessages(state);
    renderCommands(state);
}

refresh(true);
setInterval(() => refresh(false), 1000);
