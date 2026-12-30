import { mount } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import { expect, it, vi } from "vitest";
import { useAuthStore } from "@/app/stores/auth";
import WorkOrders from "@/modules/maint/WorkOrders.vue";

it("AC-MAINT-001 从历史安装发起报修，只按服务端回读动作办理，金额留空不作零", async () => {
  const pinia = createPinia();
  setActivePinia(pinia);
  const auth = useAuthStore();
  auth.setUser({
    id: "user",
    username: "虚构",
    permissions: ["maint:wo:view", "maint:wo:create"],
    menus: [],
  });
  const saved = {
    id: "doc",
    docNo: "WO-1",
    equipmentId: "old",
    version: 0,
    status: "DRAFT",
    availableActions: ["confirm-repair"],
  };
  let writes = 0,
    reads = 0;
  vi.stubGlobal(
    "fetch",
    vi.fn(async (request: Request) => {
      const path = new URL(request.url).pathname.replace(/^\/api\/v1/, "");
      if (path.endsWith("/installations"))
        return Response.json({
          items: [
            {
              equipmentId: "old",
              id: "hist",
              locationId: "place",
              tagNo: "P-2101A",
              installedAt: "2020-01-01T00:00:00+08:00",
            },
          ],
        });
      if (request.method === "POST") {
        expect(path).toBe("/maint/desk");
        expect(await request.json()).toEqual({ report: {
          equipmentId: "old",
          locationId: "place",
          installationId: "hist",
          occurredAt: "2020-01-01T23:59:00+08:00",
          symptom: "异响",
        }, photos: [] });
        expect(request.headers.get("Idempotency-Key")).toMatch(/^[0-9a-f-]{36}$/i);
        writes++;
        return Response.json({ id: saved.id, appliedVersion: saved.version });
      }
      if (request.method === "GET" && path === "/maint/work-orders/doc") {
        reads++;
        return Response.json(saved);
      }
      if (request.method === "GET" && path === "/maint/work-orders") return Response.json([]);
      throw new Error("未约定的工单请求 " + request.method + " " + path);
    }),
  );
  const w = mount(WorkOrders, {
    props: { equipmentId: "old", installationId: "hist" },
    global: { plugins: [pinia] },
  });
  try {
    await w.get("button").trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("P-2101A"));
    await w.get('input[type="datetime-local"]').setValue("2020-01-01T23:59");
    await w.get("textarea").setValue("异响");
    await w.get("[data-report]").trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("WO-1"));
    expect(writes).toBe(1);
    expect(reads).toBe(1);
    expect(w.find('[data-action="dispatch"]').exists()).toBe(false);
    await w.get('[data-action="confirm-repair"]').trigger("click");
    expect(w.get("[data-confirm]").attributes("disabled")).toBeDefined();
    await w.get('input[type="number"]').setValue("0");
    expect(w.get("[data-confirm]").attributes("disabled")).toBeUndefined();
    auth.setUser({ id: "other", username: "换班", permissions: [], menus: [] });
    await vi.waitFor(() => expect(w.text()).not.toContain("WO-1"));
  } finally {
    w.unmount();
    vi.unstubAllGlobals();
  }
});

it("AC-MAINT-005 准备中没有服务器开工动作时显示依据缺口，不能代开工", async () => {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore(pinia).setUser({
    id: "user",
    username: "虚构",
    permissions: ["maint:wo:view", "maint:wo:execute"],
    menus: [],
  });
  const row = {
    id: "wo",
    equipmentId: "old",
    docNo: "WO-2",
    status: "PREPARING",
    version: 5,
    availableActions: [],
    blockedReason: "许可依据待核",
  };
  vi.stubGlobal(
    "fetch",
    vi.fn(async (request: Request) =>
      Response.json(
        request.url.includes("/wo") && request.url.endsWith("/wo")
          ? row
          : [row],
      ),
    ),
  );
  const w = mount(WorkOrders, {
    props: { equipmentId: "old" },
    global: { plugins: [pinia] },
  });
  try {
    await w.get("button").trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("WO-2"));
    await w.findAll("button")[1]!.trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("许可依据待核"));
    expect(w.find('[data-action="start"]').exists()).toBe(false);
  } finally {
    w.unmount();
    vi.unstubAllGlobals();
  }
});

it("AC-MAINT-016 只选本单已有照片和实际停机区间，提交后按新版本回读", async () => {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore(pinia).setUser({
    id: "a",
    username: "虚构",
    permissions: ["maint:wo:view", "maint:wo:execute"],
    menus: [],
  });
  const order = {
    id: "one",
    equipmentId: "eq",
    version: 6,
    docNo: "WO-3",
    status: "IN_PROGRESS",
    availableActions: ["record-completion"],
  };
  const sent: unknown[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (r: Request) => {
      if (r.url.endsWith("/logs")) {
        if (r.method === "POST") {
          sent.push(await r.json());
          order.version++;
          order.availableActions = ["complete"];
          return Response.json(order);
        }
        return Response.json({ photos: [{ id: "photo", name: "泵体.jpg" }] });
      }
      return Response.json(r.url.endsWith("/one") ? order : [order]);
    }),
  );
  const w = mount(WorkOrders, {
    props: { equipmentId: "eq" },
    global: { plugins: [pinia] },
  });
  try {
    await w.get("button").trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("WO-3"));
    await w.findAll("button")[1]!.trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("登记完工原件"));
    await w.get('[data-action="record-completion"]').trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("泵体.jpg"));
    expect(w.get("[data-confirm]").attributes("disabled")).toBeDefined();
    await w.get("[data-photo]").setValue("photo");
    await w.get("[data-stop]").setValue("2020-01-01T23:59");
    await w.get("[data-end]").setValue("2020-01-01T23:57");
    expect(w.get("[data-confirm]").attributes("disabled")).toBeDefined();
    await w.get("[data-end]").setValue("2020-01-02T00:17");
    await w.get("[data-confirm]").trigger("click");
    await vi.waitFor(() =>
      expect(w.find('[data-action="complete"]').exists()).toBe(true),
    );
    expect(sent).toEqual([
      {
        version: 6,
        photoId: "photo",
        shutdownStart: "2020-01-01T23:59:00+08:00",
        shutdownEnd: "2020-01-02T00:17:00+08:00",
      },
    ]);
  } finally {
    w.unmount();
    vi.unstubAllGlobals();
  }
});

it("AC-SPARE-005 只选有权机旁项，原行不可重填，未登记数量不提交", async () => {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore(pinia).setUser({
    id: "a",
    username: "虚构",
    permissions: [
      "maint:wo:view",
      "maint:wo:execute",
      "spare:side:view",
      "spare:side:manage",
    ],
    menus: [],
  });
  const order = {
    id: "one",
    equipmentId: "eq",
    version: 10,
    docNo: "WO-4",
    status: "IN_PROGRESS",
    availableActions: ["record-side-materials"],
  };
  const sent: unknown[] = [];
  const old = {
    lineId: "stable",
    itemId: "i",
    storeId: "s",
    quantity: 2,
    part: "端盖",
  };
  vi.stubGlobal(
    "fetch",
    vi.fn(async (r: Request) => {
      if (r.url.endsWith("/side-materials")) {
        if (r.method === "POST") {
          sent.push(await r.json());
          order.version++;
          order.availableActions = [];
          return Response.json(order);
        }
        return Response.json({
          lines: [old],
          posted: ["stable"],
          choices: [
            {
              itemId: "i",
              storeId: "s",
              storeName: "一号库",
              itemName: "密封圈",
              unit: "件",
            },
          ],
        });
      }
      return Response.json(r.url.endsWith("/one") ? order : [order]);
    }),
  );
  const w = mount(WorkOrders, {
    props: { equipmentId: "eq" },
    global: { plugins: [pinia] },
  });
  try {
    await w.get("button").trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("WO-4"));
    await w.findAll("button")[1]!.trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("登记机旁实耗"));
    await w.get('[data-action="record-side-materials"]').trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("密封圈"));
    expect(w.text()).toContain("已记账");
    await w.get("[data-add-line]").trigger("click");
    expect(w.get("[data-confirm]").attributes("disabled")).toBeDefined();
    await w.get("[data-item]").setValue("i");
    await w.get("[data-part]").setValue("泵体");
    await w.get("[data-qty]").setValue("1");
    await w.get("[data-confirm]").trigger("click");
    await vi.waitFor(() =>
      expect(sent).toEqual([
        {
          version: 10,
          lines: [
            old,
            { itemId: "i", storeId: "s", quantity: 1, part: "泵体" },
          ],
        },
      ]),
    );
  } finally {
    w.unmount();
    vi.unstubAllGlobals();
  }
});

it("AC-MAINT-003 改派必须选新单位并填写原因", async () => {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore(pinia).setUser({
    id: "d",
    username: "虚构",
    permissions: ["maint:wo:view", "maint:wo:dispatch"],
    menus: [],
  });
  const order = {
    id: "one",
    equipmentId: "eq",
    version: 5,
    docNo: "WO-5",
    status: "PREPARING",
    units: [{ id: "next", name: "新执行单位" }],
    availableActions: ["reassign"],
  };
  const sent: unknown[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (r: Request) => {
      if (r.method === "POST") {
        sent.push(await r.json());
        order.version++;
        order.availableActions = [];
        return Response.json(order);
      }
      return Response.json(r.url.endsWith("/one") ? order : [order]);
    }),
  );
  const w = mount(WorkOrders, {
    props: { equipmentId: "eq" },
    global: { plugins: [pinia] },
  });
  try {
    await w.get("button").trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("WO-5"));
    await w.findAll("button")[1]!.trigger("click");
    await vi.waitFor(() =>
      expect(w.find('[data-action="reassign"]').exists()).toBe(true),
    );
    await w.get('[data-action="reassign"]').trigger("click");
    await w.get("select").setValue("next");
    expect(w.get("[data-confirm]").attributes("disabled")).toBeDefined();
    await w.get("textarea").setValue("专业调整");
    await w.get("[data-confirm]").trigger("click");
    await vi.waitFor(() =>
      expect(sent).toEqual([
        { version: 5, execOrgId: "next", reason: "专业调整" },
      ]),
    );
  } finally {
    w.unmount();
    vi.unstubAllGlobals();
  }
});

it("AC-MAINT-007 暂停只可选择有效原因，缺少恢复依据不显示恢复", async () => {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore(pinia).setUser({
    id: "w",
    username: "虚构",
    permissions: ["maint:wo:view", "maint:wo:execute"],
    menus: [],
  });
  const order = {
    id: "one",
    equipmentId: "eq",
    version: 6,
    docNo: "WO-7",
    status: "IN_PROGRESS",
    availableActions: ["suspend"],
  };
  const sent: unknown[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (r: Request) => {
      if (r.url.endsWith("/dicts"))
        return Response.json([
          {
            code: "WO_SUSPEND_REASON",
            items: [
              { code: "SPARE", enabled: true, name: "等备件" },
              { code: "BAD", enabled: false, name: "停用原因" },
            ],
          },
        ]);
      if (r.method === "POST") {
        sent.push(await r.json());
        order.version++;
        order.status = "SUSPENDED";
        order.availableActions = [];
        return Response.json(order);
      }
      return Response.json(r.url.endsWith("/one") ? order : [order]);
    }),
  );
  const w = mount(WorkOrders, {
    props: { equipmentId: "eq" },
    global: { plugins: [pinia] },
  });
  try {
    await w.get("button").trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("WO-7"));
    await w.findAll("button")[1]!.trigger("click");
    await vi.waitFor(() =>
      expect(w.find('[data-action="suspend"]').exists()).toBe(true),
    );
    await w.get('[data-action="suspend"]').trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("等备件"));
    expect(w.text()).not.toContain("停用原因");
    expect(w.get("[data-confirm]").attributes("disabled")).toBeDefined();
    await w.get("select").setValue("SPARE");
    await w.get("[data-confirm]").trigger("click");
    await vi.waitFor(() =>
      expect(sent).toEqual([{ version: 6, reason: "SPARE" }]),
    );
    expect(w.find('[data-action="resume"]').exists()).toBe(false);
  } finally {
    w.unmount();
    vi.unstubAllGlobals();
  }
});

it("AC-MAINT-008 临时处理须明确选用原事实或新事实", async () => {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore(pinia).setUser({
    id: "w",
    username: "虚构",
    permissions: ["maint:wo:view", "maint:wo:execute"],
    menus: [],
  });
  const order = {
    id: "one",
    equipmentId: "eq",
    version: 9,
    docNo: "WO-8",
    status: "IN_PROGRESS",
    availableActions: ["complete", "complete-temporary"],
  };
  const sent: unknown[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (r: Request) => {
      if (r.url.endsWith("/follow-ups"))
        return Response.json([
          {
            factId: "history",
            orderId: "two",
            docNo: "WO-9",
            part: "泵体",
            measure: "应急密封",
            parent: false,
          },
        ]);
      if (r.method === "POST") {
        sent.push([r.url.split("/").pop(), await r.json()]);
        order.version++;
        order.availableActions = [];
        return Response.json(order);
      }
      return Response.json(r.url.endsWith("/one") ? order : [order]);
    }),
  );
  const w = mount(WorkOrders, {
    props: { equipmentId: "eq" },
    global: { plugins: [pinia] },
  });
  try {
    await w.get("button").trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("WO-8"));
    await w.findAll("button")[1]!.trigger("click");
    await vi.waitFor(() =>
      expect(w.find('[data-action="complete-temporary"]').exists()).toBe(true),
    );
    await w.get('[data-action="complete-temporary"]').trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("WO-9"));
    expect(w.get("[data-confirm]").attributes("disabled")).toBeDefined();
    await w.get("[data-fact]").setValue("history");
    await w.findAll("input")[1]!.setValue("异响");
    await w.get("textarea").setValue("磨损");
    await w.get("[data-tech]").setValue("DEFECTIVE");
    await w.get("[data-confirm]").trigger("click");
    await vi.waitFor(() =>
      expect(sent).toEqual([
        [
          "complete-temporary",
          {
            version: 9,
            newFact: false,
            factId: "history",
            record: {
              part: "泵体",
              mode: "异响",
              cause: "磨损",
              measure: "应急密封",
              repairResult: "TEMPORARY",
              techStatus: "DEFECTIVE",
            },
          },
        ],
      ]),
    );
  } finally {
    w.unmount();
    vi.unstubAllGlobals();
  }
});

it("AC-SPARE-005 退料核可退数量和原因，不传库存流水号", async () => {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore(pinia).setUser({
    id: "w",
    username: "虚构",
    permissions: ["maint:wo:view", "maint:wo:execute"],
    menus: [],
  });
  const order = {
    id: "one",
    equipmentId: "eq",
    version: 19,
    docNo: "WO-19",
    status: "IN_PROGRESS",
    availableActions: ["record-side-return"],
  };
  const sent: unknown[] = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (r: Request) => {
      if (r.method === "POST") {
        sent.push(await r.json());
        order.version++;
        order.availableActions = [];
        return Response.json(order);
      }
      if (r.url.endsWith("side-returns"))
        return Response.json([
          {
            lineId: "first",
            part: "泵体",
            name: "密封",
            unit: "件",
            remaining: 1,
            quantity: 3,
          },
        ]);
      return Response.json(r.url.endsWith("/one") ? order : [order]);
    }),
  );
  const w = mount(WorkOrders, {
    props: { equipmentId: "eq" },
    global: { plugins: [pinia] },
  });
  try {
    await w.get("button").trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("WO-19"));
    await w.findAll("button")[1]!.trigger("click");
    await vi.waitFor(() =>
      expect(w.find('[data-action="record-side-return"]').exists()).toBe(true),
    );
    await w.get('[data-action="record-side-return"]').trigger("click");
    await vi.waitFor(() => expect(w.text()).toContain("密封"));
    await w.get("select").setValue("first");
    await w.get("[data-back]").setValue("2");
    await w.get("textarea").setValue("实物退回");
    expect(w.get("[data-confirm]").attributes("disabled")).toBeDefined();
    await w.get("[data-back]").setValue("1");
    await w.get("[data-confirm]").trigger("click");
    await vi.waitFor(() =>
      expect(sent).toEqual([
        { version: 19, lineId: "first", quantity: 1, reason: "实物退回" },
      ]),
    );
  } finally {
    w.unmount();
    vi.unstubAllGlobals();
  }
});
