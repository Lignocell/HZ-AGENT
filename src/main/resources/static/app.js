const conversation = document.querySelector("#conversation");
const form = document.querySelector("#chat-form");
const input = document.querySelector("#message-input");
const sendButton = document.querySelector("#send-button");
const stopButton = document.querySelector("#stop-button");
const statusText = document.querySelector("#request-status");
const characterCount = document.querySelector("#character-count");

let activeController = null;

function createMessage(role, content = "") {
    const message = document.createElement("article");
    message.className = `message message-${role}`;

    const label = document.createElement("p");
    label.className = "message-label";
    label.textContent = role === "user" ? "YOU" : "HZ AGENT";

    const body = document.createElement("p");
    body.className = "message-content";
    body.textContent = content;

    message.append(label, body);
    conversation.append(message);
    scrollToLatest();

    return {message, body};
}

function scrollToLatest() {
    conversation.scrollTop = conversation.scrollHeight;
}

function setGenerating(generating) {
    input.disabled = generating;
    sendButton.disabled = generating;
    stopButton.hidden = !generating;
}

function setStatus(message, kind = "normal") {
    statusText.textContent = message;
    statusText.dataset.kind = kind;
}

function resizeInput() {
    input.style.height = "auto";
    input.style.height = `${Math.min(input.scrollHeight, 150)}px`;
    characterCount.textContent = `${input.value.length} / 2000`;
}

function parseEvent(rawEvent, onMessage, onDone, onError) {
    let eventName = "message";
    const dataLines = [];

    for (const line of rawEvent.split(/\r?\n/)) {
        if (line.startsWith("event:")) {
            eventName = line.slice(6).trim();
        } else if (line.startsWith("data:")) {
            dataLines.push(line.slice(5));
        }
    }

    if (eventName === "done") {
        onDone();
        return;
    }

    if (dataLines.length === 0) {
        return;
    }

    const data = dataLines.join("\n");
    const payload = JSON.parse(data);

    if (eventName === "error") {
        onError(typeof payload === "string" ? payload : "流式请求失败");
        return;
    }

    const chunk = payload;
    if (typeof chunk === "string") {
        onMessage(chunk);
    }
}

async function readEventStream(response, onMessage, onDone, onError) {
    if (!response.body) {
        throw new Error("浏览器不支持流式响应");
    }

    const reader = response.body.getReader();
    const decoder = new TextDecoder("utf-8");
    let buffer = "";

    while (true) {
        const {value, done} = await reader.read();
        buffer += decoder.decode(value ?? new Uint8Array(), {stream: !done});

        const events = buffer.split(/\r?\n\r?\n/);
        buffer = events.pop() ?? "";

        for (const event of events) {
            if (event.trim()) {
                parseEvent(event, onMessage, onDone, onError);
            }
        }

        if (done) {
            if (buffer.trim()) {
                parseEvent(buffer, onMessage, onDone, onError);
            }
            break;
        }
    }
}

async function getErrorMessage(response) {
    try {
        const payload = await response.json();
        return payload.error || payload.message || `请求失败：${response.status}`;
    } catch {
        return `请求失败：${response.status}`;
    }
}

form.addEventListener("submit", async event => {
    event.preventDefault();

    const message = input.value.trim();
    if (!message || activeController) {
        return;
    }

    document.querySelector(".welcome-card")?.remove();
    createMessage("user", message);
    const assistant = createMessage("assistant");
    assistant.body.classList.add("typing-cursor");

    input.value = "";
    resizeInput();
    setGenerating(true);
    setStatus("正在生成回答...");

    const controller = new AbortController();
    activeController = controller;
    let receivedDone = false;

    try {
        const response = await fetch("/api/chat/stream", {
            method: "POST",
            headers: {
                "Content-Type": "application/json",
                "Accept": "text/event-stream"
            },
            body: JSON.stringify({message}),
            signal: controller.signal
        });

        if (!response.ok) {
            throw new Error(await getErrorMessage(response));
        }

        await readEventStream(
                response,
                chunk => {
                    assistant.body.textContent += chunk;
                    scrollToLatest();
                },
                () => {
                    receivedDone = true;
                },
                message => {
                    throw new Error(message);
                }
        );

        if (!receivedDone) {
            throw new Error("响应意外中断，请重试");
        }

        setStatus("回答完成");
    } catch (error) {
        if (error.name === "AbortError") {
            setStatus("已停止生成");
            if (!assistant.body.textContent) {
                assistant.body.textContent = "生成已停止。";
            }
        } else {
            assistant.message.classList.add("message-error");
            assistant.body.textContent = error.message || "请求失败，请稍后重试。";
            setStatus(assistant.body.textContent, "error");
        }
    } finally {
        assistant.body.classList.remove("typing-cursor");
        activeController = null;
        setGenerating(false);
        input.focus();
    }
});

stopButton.addEventListener("click", () => {
    activeController?.abort();
});

input.addEventListener("input", resizeInput);

input.addEventListener("keydown", event => {
    if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
        event.preventDefault();
        form.requestSubmit();
    }
});

window.addEventListener("pagehide", () => {
    activeController?.abort();
});

resizeInput();
