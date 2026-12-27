(() => {
  const state = {
    rgThreadId: null,
    rgDrafts: [],
    rcaThreadId: null
  };

  const $ = (id) => document.getElementById(id);
  const apiBase = () => ($("apiBaseInput").value || "").trim().replace(/\/+$/, "");

  function showToast(msg, isError = false) {
    const el = $("toastBox");
    el.textContent = msg;
    el.style.borderColor = isError ? "#ef4444" : "#3b82f6";
    el.classList.remove("hidden");
    setTimeout(() => el.classList.add("hidden"), 4000);
  }

  async function apiJson(path, options = {}) {
    const resp = await fetch(apiBase() + path, {
      headers: { "Content-Type": "application/json", ...(options.headers || {}) },
      ...options
    });
    const body = await resp.json();
    if (body && typeof body.code === "number" && body.code !== 200) {
      throw new Error(body.message || "接口返回异常");
    }
    return body.data !== undefined ? body.data : body;
  }

  /**
   * 通用 POST SSE 流解析器（突破原生 EventSource 仅支持 GET 的限制）
   */
  async function readSseStream(path, bodyObj, onEvent) {
    const resp = await fetch(apiBase() + path, {
      method: "POST",
      headers: { "Content-Type": "application/json", "Accept": "text/event-stream" },
      body: bodyObj ? JSON.stringify(bodyObj) : undefined
    });
    if (!resp.ok) {
      throw new Error("SSE 连接失败 HTTP " + resp.status);
    }
    const reader = resp.body.getReader();
    const decoder = new TextDecoder("utf-8");
    let buffer = "";

    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      const blocks = buffer.split("\n\n");
      buffer = blocks.pop() || "";
      for (const block of blocks) {
        const dataLines = block.split("\n")
          .filter((l) => l.startsWith("data:"))
          .map((l) => l.slice(5).trim());
        if (!dataLines.length) continue;
        try {
          onEvent(JSON.parse(dataLines.join("\n")));
        } catch (e) {
          console.warn("SSE JSON 解析忽略:", dataLines.join("\n"));
        }
      }
    }
  }

  function appendTimeline(containerId, ev) {
    const box = $(containerId);
    if (box.querySelector(".empty-tip")) box.innerHTML = "";
    const item = document.createElement("div");
    item.className = "timeline-item " + (ev.eventType || "");
    const ts = ev.timestamp ? new Date(ev.timestamp).toLocaleTimeString() : new Date().toLocaleTimeString();
    item.innerHTML = `
      <div class="timeline-meta">
        <span><strong>${ev.nodeName || "-"}</strong> · ${ev.eventType || "EVENT"}</span>
        <span>${ts}</span>
      </div>
      <div>${escapeHtml(ev.message || "")}</div>
    `;
    box.appendChild(item);
    box.scrollTop = box.scrollHeight;
  }

  function escapeHtml(str) {
    return String(str ?? "")
      .replace(/&/g, "&amp;").replace(/</g, "&lt;")
      .replace(/>/g, "&gt;").replace(/"/g, "&quot;");
  }

  // ==================== 导航切换 ====================
  const titles = {
    rulegen: "智能建规 Agent（Workflow A）",
    rca: "异常根因排查 Multi-Agent（Workflow B）",
    setup: "数据源与企业标准混合 RAG 知识库",
    trace: "Agent 全链路可观测与 Token 统计"
  };

  document.querySelectorAll(".nav-item").forEach((btn) => {
    btn.addEventListener("click", () => {
      document.querySelectorAll(".nav-item").forEach((b) => b.classList.remove("active"));
      document.querySelectorAll(".tab-panel").forEach((p) => p.classList.remove("active"));
      btn.classList.add("active");
      const tab = btn.dataset.tab;
      $("tab-" + tab).classList.add("active");
      $("pageTitle").textContent = titles[tab] || tab;
    });
  });

  // ==================== Tab 1: 智能建规 ====================
  $("btnStartRuleGen").addEventListener("click", async () => {
    $("rgTimeline").innerHTML = "";
    $("rgApprovalCard").classList.add("hidden");
    const payload = {
      datasourceId: Number($("rgDsId").value),
      tableName: $("rgTableName").value.trim(),
      userRequirement: $("rgReq").value.trim()
    };
    try {
      await readSseStream("/api/v1/rules/generate/stream", payload, (ev) => {
        appendTimeline("rgTimeline", ev);
        if (ev.eventType === "INTERRUPTED" && ev.payload) {
          renderRuleDrafts(ev.threadId, ev.payload.draftRules || []);
        }
      });
    } catch (e) {
      showToast("智能建规流式执行失败: " + e.message, true);
    }
  });

  function renderRuleDrafts(threadId, drafts) {
    state.rgThreadId = threadId;
    state.rgDrafts = drafts;
    $("rgThreadId").textContent = threadId;
    $("rgApprovalCard").classList.remove("hidden");
    $("rgDraftList").innerHTML = drafts.map((r, idx) => `
      <div class="rule-item">
        <div class="rule-head">
          <label>
            <input type="checkbox" class="rg-check" data-idx="${idx}" ${r.verified ? "checked" : "disabled"} />
            <strong>${escapeHtml(r.ruleName)}</strong>
            <span class="badge badge-info">${escapeHtml(r.dimension)}</span>
            <span class="badge badge-warn">${escapeHtml(r.standardRef || "BEST_PRACTICE")}</span>
          </label>
          <span class="badge ${r.verified ? "badge-ok" : "badge-fail"}">
            ${r.verified ? "沙箱通过 · 试跑值=" + r.sampleMetricValue : "未通过: " + escapeHtml(r.verifyMessage)}
          </span>
        </div>
        <div class="muted">${escapeHtml(r.rationale || "")} | 判定: ${escapeHtml(r.operator)} ${escapeHtml(JSON.stringify(r.threshold))}</div>
        <div class="code-box">${escapeHtml(r.checkSql)}</div>
      </div>
    `).join("");
  }

  async function submitRuleApproval(approved) {
    if (!state.rgThreadId) return;
    const selectedIndices = Array.from(document.querySelectorAll(".rg-check:checked"))
      .map((el) => Number(el.dataset.idx));
    try {
      const res = await apiJson(`/api/v1/rules/generate/${state.rgThreadId}/approve`, {
        method: "POST",
        body: JSON.stringify({
          approved,
          approver: $("rgApprover").value.trim() || "data_owner",
          selectedIndices
        })
      });
      showToast(approved
        ? `审批通过，已正式生效 ${(res.state.savedRuleIds || []).length} 条质量规则`
        : "已驳回本次规则草稿");
      $("rgApprovalCard").classList.add("hidden");
      loadActiveRules();
    } catch (e) {
      showToast("审批提交失败: " + e.message, true);
    }
  }

  $("btnApproveRules").addEventListener("click", () => submitRuleApproval(true));
  $("btnRejectRules").addEventListener("click", () => submitRuleApproval(false));
  $("btnLoadRules").addEventListener("click", loadActiveRules);

  async function loadActiveRules() {
    try {
      const rules = await apiJson("/api/v1/rules");
      if (!rules.length) {
        $("activeRulesContainer").innerHTML = `<div class="empty-tip">暂无已生效规则。</div>`;
        return;
      }
      $("activeRulesContainer").innerHTML = `
        <table>
          <thead><tr><th>ID</th><th>表名</th><th>规则名称</th><th>维度</th><th>标准编号</th><th>操作</th></tr></thead>
          <tbody>
            ${rules.map((r) => `
              <tr>
                <td>#${r.id}</td>
                <td><code>${escapeHtml(r.tableName)}</code></td>
                <td>${escapeHtml(r.ruleName)}</td>
                <td><span class="badge badge-info">${escapeHtml(r.dimension)}</span></td>
                <td>${escapeHtml(r.standardRef || "-")}</td>
                <td><button class="btn btn-primary btn-sm" onclick="window.__execRule(${r.id})">▶ 立即巡检</button></td>
              </tr>
            `).join("")}
          </tbody>
        </table>
      `;
    } catch (e) {
      showToast("加载规则列表失败: " + e.message, true);
    }
  }

  window.__execRule = async (ruleId) => {
    try {
      const out = await apiJson(`/api/v1/rules/${ruleId}/execute`, { method: "POST" });
      if (out.passed) {
        showToast(`巡检通过！指标值=${out.metricValue} (${out.durationMs}ms)`);
      } else {
        showToast(`🚨 巡检告警！已生成异常事件 #${out.triggeredIncident?.incidentId}，请前往“异常根因排查”查看`, true);
      }
    } catch (e) {
      showToast("执行规则失败: " + e.message, true);
    }
  };

  // ==================== Tab 2: 异常根因排查 ====================
  $("btnRefreshIncidents").addEventListener("click", loadIncidents);

  async function loadIncidents() {
    try {
      const list = await apiJson("/api/v1/incidents");
      if (!list.length) {
        $("incidentList").innerHTML = `<div class="empty-tip">暂无异常事件。</div>`;
        return;
      }
      $("incidentList").innerHTML = list.map((inc) => `
        <div class="incident-item">
          <div class="rule-head">
            <div>
              <strong>#${inc.id} · <code>${escapeHtml(inc.tableName)}</code></strong>
              <span class="badge badge-warn">${escapeHtml(inc.status)}</span>
              <span class="badge badge-info">${escapeHtml(inc.sourcePlatform)}</span>
            </div>
            <button class="btn btn-primary btn-sm" onclick="window.__diagnose(${inc.id})">🔍 启动 Multi-Agent 排查</button>
          </div>
          <div class="muted">${escapeHtml(inc.symptomSummary)}</div>
        </div>
      `).join("");
    } catch (e) {
      showToast("加载异常事件失败: " + e.message, true);
    }
  }

  window.__diagnose = async (incidentId) => {
    $("rcaTimeline").innerHTML = "";
    $("rcaReportCard").classList.add("hidden");
    try {
      await readSseStream(`/api/v1/incidents/${incidentId}/diagnose/stream`, null, (ev) => {
        appendTimeline("rcaTimeline", ev);
        if (ev.eventType === "INTERRUPTED" && ev.payload && ev.payload.rcaReport) {
          renderRcaReport(ev.threadId, ev.payload.rcaReport);
        }
      });
      loadIncidents();
    } catch (e) {
      showToast("根因排查失败: " + e.message, true);
    }
  };

  $("btnMockWebhook").addEventListener("click", async () => {
    try {
      showToast("正在通过 Sidecar Webhook 推送模拟告警并自动排查...");
      const res = await apiJson("/api/v1/webhooks/incidents/generic?autoDiagnose=true", {
        method: "POST",
        body: JSON.stringify({
          externalId: "MOCK-" + Date.now(),
          datasourceId: Number($("rgDsId").value) || 1,
          tableName: "demo_dw.dwd_order_detail",
          columnName: "user_id",
          dimension: "COMPLETENESS",
          symptomSummary: "外部质量平台告警：dwd_order_detail 表 user_id 空值率飙升至 19%",
          actualValue: 0.19,
          baselineValue: 0.002
        })
      });
      if (res && res.state && res.state.rcaReport) {
        renderRcaReport(res.threadId, res.state.rcaReport);
      }
      loadIncidents();
      showToast("Webhook Sidecar 自动根因排查完成！");
    } catch (e) {
      showToast("模拟 Webhook 失败: " + e.message, true);
    }
  });

  function renderRcaReport(threadId, r) {
    state.rcaThreadId = threadId;
    $("rcaThreadId").textContent = threadId;
    $("rcaReportCard").classList.remove("hidden");
    $("rcaReportBody").innerHTML = `
      <div class="rca-kpi-grid">
        <div class="kpi-tile"><div class="kpi-label">根因首恶表</div><div class="kpi-val">${escapeHtml(r.rootCauseTable)}</div></div>
        <div class="kpi-tile"><div class="kpi-label">根因分类</div><div class="kpi-val">${escapeHtml(r.rootCauseCategory)}</div></div>
        <div class="kpi-tile"><div class="kpi-label">诊断置信度</div><div class="kpi-val">${Math.round((r.confidence || 0) * 100)}%</div></div>
      </div>
      <div class="rule-item">
        <strong>结论摘要</strong>
        <p style="margin-top:6px;">${escapeHtml(r.executiveSummary)}</p>
      </div>
      <div class="rule-list">
        ${(r.evidenceChain || []).map((ev) => `
          <div class="rule-item">
            <span class="badge badge-info">${escapeHtml(ev.sourceAgent)}</span>
            <strong style="margin-left:8px;">${escapeHtml(ev.finding)}</strong>
            <div class="code-box">${escapeHtml(ev.proofSnippet)}</div>
          </div>
        `).join("")}
      </div>
      ${r.suggestedFixSqlOrPatch ? `<div class="rule-item" style="margin-top:10px;"><strong>建议修复脚本 / Patch</strong><div class="code-box">${escapeHtml(r.suggestedFixSqlOrPatch)}</div></div>` : ""}
    `;
  }

  $("btnApproveRca").addEventListener("click", async () => {
    if (!state.rcaThreadId) return;
    try {
      const res = await apiJson(`/api/v1/incidents/rca/${state.rcaThreadId}/approve`, {
        method: "POST",
        body: JSON.stringify({
          approved: true,
          approver: $("rcaApprover").value.trim() || "oncall_lead",
          comment: $("rcaComment").value.trim(),
          actionChannel: "webhook"
        })
      });
      const ar = res.state.actionResult;
      showToast(`已分发通知/工单 [${ar?.externalTicketId || "OK"}]：${ar?.message || ""}`);
      loadIncidents();
    } catch (e) {
      showToast("审批分发失败: " + e.message, true);
    }
  });

  // ==================== Tab 3: 数据源 & 知识库 ====================
  $("btnCreateDs").addEventListener("click", async () => {
    try {
      const id = await apiJson("/api/v1/datasources", {
        method: "POST",
        body: JSON.stringify({
          name: $("dsName").value.trim(),
          dbType: $("dsType").value,
          jdbcUrl: $("dsUrl").value.trim(),
          username: $("dsUser").value.trim(),
          password: $("dsPass").value,
          schemaWhitelist: $("dsSchemas").value.split(",").map((s) => s.trim()).filter(Boolean)
        })
      });
      showToast("数据源创建成功，ID=" + id);
      loadDatasources();
    } catch (e) {
      showToast("创建数据源失败: " + e.message, true);
    }
  });

  $("btnRefreshDs").addEventListener("click", loadDatasources);

  async function loadDatasources() {
    try {
      const list = await apiJson("/api/v1/datasources");
      $("dsList").innerHTML = list.map((d) => `
        <div class="mini-item">
          <div class="rule-head">
            <strong>#${d.id} ${escapeHtml(d.name)} <span class="badge badge-info">${escapeHtml(d.dbType)}</span></strong>
            <button class="btn btn-secondary btn-sm" onclick="window.__testDs(${d.id})">测试连通</button>
          </div>
          <div class="muted">${escapeHtml(d.jdbcUrl)} (Schema: ${escapeHtml(d.schemaWhitelist || "default")})</div>
        </div>
      `).join("") || `<div class="empty-tip">暂无数据源</div>`;
    } catch (e) {
      showToast("查询数据源失败: " + e.message, true);
    }
  }

  window.__testDs = async (id) => {
    try {
      const ok = await apiJson(`/api/v1/datasources/${id}/test`, { method: "POST" });
      showToast(ok ? "数据源连通性测试通过 ✅" : "数据源连接失败 ❌", !ok);
    } catch (e) {
      showToast("连接异常: " + e.message, true);
    }
  };

  $("btnIngestKb").addEventListener("click", async () => {
    try {
      const res = await apiJson("/api/v1/knowledge/ingest", {
        method: "POST",
        body: JSON.stringify({
          kbType: $("kbType").value,
          docCode: $("kbDocCode").value.trim(),
          title: $("kbTitle").value.trim(),
          markdownContent: $("kbContent").value
        })
      });
      showToast(`知识入库成功！共切分 ${res.chunksIngested} 个片段`);
    } catch (e) {
      showToast("知识入库失败: " + e.message, true);
    }
  });

  $("btnSearchKb").addEventListener("click", async () => {
    try {
      const q = encodeURIComponent($("kbSearchQuery").value.trim());
      const kbType = encodeURIComponent($("kbType").value);
      const hits = await apiJson(`/api/v1/knowledge/search?kbType=${kbType}&query=${q}&topK=5`);
      $("kbSearchResults").innerHTML = hits.map((h) => `
        <div class="mini-item">
          <div class="rule-head">
            <strong>${escapeHtml(h.title)}</strong>
            <span class="badge badge-ok">RRF Score: ${h.score}</span>
          </div>
          <div class="muted">${escapeHtml(h.content)}</div>
        </div>
      `).join("") || `<div class="empty-tip">未命中相关片段</div>`;
    } catch (e) {
      showToast("检索失败: " + e.message, true);
    }
  });

  // ==================== Tab 4: Trace 可观测 ====================
  $("btnRefreshTraces").addEventListener("click", loadTraces);

  async function loadTraces() {
    try {
      const runs = await apiJson("/api/v1/traces?limit=20");
      if (!runs.length) {
        $("traceRunsContainer").innerHTML = `<div class="empty-tip">暂无执行记录。</div>`;
        return;
      }
      $("traceRunsContainer").innerHTML = `
        <table>
          <thead><tr><th>Run ID</th><th>工作流</th><th>状态</th><th>步数</th><th>Prompt / Completion Token</th><th>总耗时</th><th>回放</th></tr></thead>
          <tbody>
            ${runs.map((r) => `
              <tr>
                <td><code>${escapeHtml(r.runId)}</code></td>
                <td><span class="badge badge-info">${escapeHtml(r.workflowType)}</span></td>
                <td><span class="badge ${r.status === "COMPLETED" ? "badge-ok" : "badge-warn"}">${escapeHtml(r.status)}</span></td>
                <td>${r.totalSteps}</td>
                <td>${r.promptTokens} / ${r.completionTokens}</td>
                <td>${r.totalLatencyMs} ms</td>
                <td><button class="btn btn-secondary btn-sm" onclick="window.__viewTraceSteps('${r.runId}')">查看步骤</button></td>
              </tr>
            `).join("")}
          </tbody>
        </table>
      `;
    } catch (e) {
      showToast("加载 Trace 失败: " + e.message, true);
    }
  }

  window.__viewTraceSteps = async (runId) => {
    try {
      const steps = await apiJson(`/api/v1/traces/${runId}/steps`);
      $("traceRunIdLabel").textContent = runId;
      $("traceStepsCard").classList.remove("hidden");
      $("traceStepsList").innerHTML = steps.map((s) => `
        <div class="timeline-item ${s.success ? "COMPLETED" : "ERROR"}">
          <div class="timeline-meta">
            <span>Step #${s.stepIndex} · <strong>${escapeHtml(s.agentName)}</strong> · ${escapeHtml(s.stepType)} ${s.toolName ? "(" + escapeHtml(s.toolName) + ")" : ""}</span>
            <span>Tokens: ${s.tokensUsed} · ${s.latencyMs}ms</span>
          </div>
          <div class="muted"><strong>输出摘要：</strong>${escapeHtml(s.outputSummary || s.errorMessage || "-")}</div>
        </div>
      `).join("");
    } catch (e) {
      showToast("加载步骤明细失败: " + e.message, true);
    }
  };
})();
