#!/usr/bin/env python3
"""Generates the JMeter 5.6 plans of issue #47 into performance/jmeter (standard library only).

The .jmx files are committed and can be opened/edited in the JMeter GUI; regenerate after changing this script:
  python performance/scripts/generate_plans.py
Every secret (admin/staff password, MOCK webhook secret) is read from JMeter properties (-J...), never written here.
"""
import pathlib
from xml.sax.saxutils import escape

OUT = pathlib.Path(__file__).resolve().parents[1] / "jmeter"


# ---------------------------------------------------------------- XML helpers
def prop(kind, name, value):
    return f'<{kind}Prop name="{escape(name)}">{escape(str(value))}</{kind}Prop>'


def s(name, value):
    return prop("string", name, value)


def b(name, value):
    return prop("bool", name, "true" if value else "false")


def i(name, value):
    return prop("int", name, value)


def l(name, value):
    return prop("long", name, value)


class E:
    """A test element with its children (hashTree)."""

    def __init__(self, tag, gui, cls, name, props, children=None, enabled=True):
        self.tag, self.gui, self.cls, self.name, self.props = tag, gui, cls, name, props
        self.children = list(children or [])
        self.enabled = enabled

    def xml(self, indent=2):
        pad = " " * indent
        out = [f'{pad}<{self.tag} guiclass="{self.gui}" testclass="{self.cls}" testname="{escape(self.name)}" enabled="{str(self.enabled).lower()}">']
        out += [f"{pad}  {p}" for p in self.props]
        out.append(f"{pad}</{self.tag}>")
        out.append(f"{pad}<hashTree>")
        out += [c.xml(indent + 2) for c in self.children]
        out.append(f"{pad}</hashTree>")
        return "\n".join(out)


def arguments(name, pairs):
    rows = "".join(
        f'<elementProp name="{escape(k)}" elementType="Argument">{s("Argument.name", k)}{s("Argument.value", v)}{s("Argument.metadata", "=")}</elementProp>'
        for k, v in pairs)
    return f'<elementProp name="{name}" elementType="Arguments" guiclass="ArgumentsPanel" testclass="Arguments" enabled="true"><collectionProp name="Arguments.arguments">{rows}</collectionProp></elementProp>'


def test_plan(name, comment, variables, children):
    return E("TestPlan", "TestPlanGui", "TestPlan", name,
             [s("TestPlan.comments", comment), b("TestPlan.functional_mode", False), b("TestPlan.tearDown_on_shutdown", True),
              b("TestPlan.serialize_threadgroups", False), arguments("TestPlan.user_defined_variables", variables), s("TestPlan.user_define_classpath", "")],
             children)


def loop(loops):
    return f'<elementProp name="ThreadGroup.main_controller" elementType="LoopController" guiclass="LoopControlPanel" testclass="LoopController" enabled="true">{b("LoopController.continue_forever", False)}{s("LoopController.loops", loops)}</elementProp>'


def thread_group(name, threads, ramp, duration=None, loops="-1", delay="0", children=(), kind="ThreadGroup"):
    gui = {"ThreadGroup": "ThreadGroupGui", "SetupThreadGroup": "SetupThreadGroupGui", "PostThreadGroup": "PostThreadGroupGui"}[kind]
    props = [s("ThreadGroup.on_sample_error", "continue"), loop(loops), s("ThreadGroup.num_threads", threads), s("ThreadGroup.ramp_time", ramp),
             b("ThreadGroup.scheduler", duration is not None), s("ThreadGroup.duration", duration or ""), s("ThreadGroup.delay", delay),
             b("ThreadGroup.same_user_on_next_iteration", True)]
    return E(kind, gui, kind, name, props, children)


def http_defaults():
    return E("ConfigTestElement", "HttpDefaultsGui", "ConfigTestElement", "HTTP Request Defaults (host/port from -Jhost -Jport)",
             [arguments("HTTPsampler.Arguments", []), s("HTTPSampler.domain", "${__P(host,127.0.0.1)}"), s("HTTPSampler.port", "${__P(port,18080)}"),
              s("HTTPSampler.protocol", "${__P(protocol,http)}"), s("HTTPSampler.contentEncoding", "UTF-8"), s("HTTPSampler.implementation", "HttpClient4"),
              s("HTTPSampler.connect_timeout", "5000"), s("HTTPSampler.response_timeout", "30000")])


def headers(name, pairs):
    rows = "".join(f'<elementProp name="" elementType="Header">{s("Header.name", k)}{s("Header.value", v)}</elementProp>' for k, v in pairs)
    return E("HeaderManager", "HeaderPanel", "HeaderManager", name, [f'<collectionProp name="HeaderManager.headers">{rows}</collectionProp>'])


def csv(name, filename, variables, recycle=True, stop_thread=False, share="shareMode.all"):
    return E("CSVDataSet", "TestBeanGUI", "CSVDataSet", name,
             [s("filename", filename), s("fileEncoding", "UTF-8"), s("variableNames", variables), b("ignoreFirstLine", True), s("delimiter", ","),
              b("quotedData", False), b("recycle", recycle), b("stopThread", stop_thread), s("shareMode", share)])


def http(name, method, path, body=None, children=()):
    props = [s("HTTPSampler.path", path), s("HTTPSampler.method", method), b("HTTPSampler.follow_redirects", False), b("HTTPSampler.auto_redirects", False),
             b("HTTPSampler.use_keepalive", True), b("HTTPSampler.DO_MULTIPART_POST", False), s("HTTPSampler.contentEncoding", "UTF-8")]
    if body is not None:
        props += [b("HTTPSampler.postBodyRaw", True),
                  f'<elementProp name="HTTPsampler.Arguments" elementType="Arguments"><collectionProp name="Arguments.arguments">'
                  f'<elementProp name="" elementType="HTTPArgument">{b("HTTPArgument.always_encode", False)}{s("Argument.value", body)}{s("Argument.metadata", "=")}</elementProp>'
                  f'</collectionProp></elementProp>']
    else:
        props.append(arguments("HTTPsampler.Arguments", []))
    return E("HTTPSamplerProxy", "HttpTestSampleGui", "HTTPSamplerProxy", name, props, children)


def status_assert(codes, name=None):
    # Regex "matches" on the response code, e.g. 201|409; assume_success=false keeps JMeter's own 4xx/5xx failure logic overridden.
    return E("ResponseAssertion", "AssertionGui", "ResponseAssertion", name or f"status {codes}",
             [f'<collectionProp name="Asserion.test_strings">{s("0", codes)}</collectionProp>', s("Assertion.custom_message", ""),
              s("Assertion.test_field", "Assertion.response_code"), b("Assertion.assume_success", True), i("Assertion.test_type", 1)])


def json_extract(names, paths, defaults, match="1"):
    return E("JSONPostProcessor", "JSONPostProcessorGui", "JSONPostProcessor", f"extract {names}",
             [s("JSONPostProcessor.referenceNames", names), s("JSONPostProcessor.jsonPathExprs", paths), s("JSONPostProcessor.match_numbers", match),
              s("JSONPostProcessor.defaultValues", defaults)])


def regex_extract(name, expr, template, default):
    return E("RegexExtractor", "RegexExtractorGui", "RegexExtractor", f"extract {name}",
             [s("RegexExtractor.useHeaders", "false"), s("RegexExtractor.refname", name), s("RegexExtractor.regex", expr),
              s("RegexExtractor.template", template), s("RegexExtractor.default", default), b("RegexExtractor.default_empty_value", False),
              s("RegexExtractor.match_number", "1")])


def jsr223(kind, name, script):
    gui = "TestBeanGUI"
    return E(kind, gui, kind, name, [s("scriptLanguage", "groovy"), s("parameters", ""), s("filename", ""), s("cacheKey", "true"), s("script", script)])


def transaction(name, children, include_timers=False):
    return E("TransactionController", "TransactionControllerGui", "TransactionController", name,
             [b("TransactionController.includeTimers", include_timers), b("TransactionController.parent", False)], children)


def simple(name, children):
    return E("GenericController", "LogicControllerGui", "GenericController", name, [], children)


def once(name, children):
    return E("OnceOnlyController", "OnceOnlyControllerGui", "OnceOnlyController", name, [], children)


def if_ctrl(name, condition, children):
    return E("IfController", "IfControllerPanel", "IfController", name,
             [s("IfController.condition", condition), b("IfController.evaluateAll", False), b("IfController.useExpression", True)], children)


def while_ctrl(name, condition, children):
    return E("WhileController", "WhileControllerGui", "WhileController", name, [s("WhileController.condition", condition)], children)


def include(name, path):
    return E("IncludeController", "IncludeControllerGui", "IncludeController", name, [s("IncludeController.includepath", path)])


def uniform_timer(offset_ms, range_ms, name="think time"):
    return E("UniformRandomTimer", "UniformRandomTimerGui", "UniformRandomTimer", name,
             [s("ConstantTimer.delay", offset_ms), s("RandomTimer.range", range_ms)])


def constant_timer(ms, name="poll interval"):
    return E("ConstantTimer", "ConstantTimerGui", "ConstantTimer", name, [s("ConstantTimer.delay", ms)])


def sync_timer(group, timeout_ms="30000"):
    return E("SyncTimer", "TestBeanGUI", "SyncTimer", "release together", [s("groupSize", group), s("timeoutInMs", timeout_ms)])


def fragment(name, comment, children):
    return E("TestFragmentController", "TestFragmentControllerGui", "TestFragmentController", name, [s("TestPlan.comments", comment)], children)


def write(file_name, plan):
    path = OUT / file_name
    path.parent.mkdir(parents=True, exist_ok=True)
    text = '<?xml version="1.0" encoding="UTF-8"?>\n<jmeterTestPlan version="1.2" properties="5.0" jmeter="5.6.3">\n  <hashTree>\n' + plan.xml(4) + "\n  </hashTree>\n</jmeterTestPlan>\n"
    path.write_text(text, encoding="utf-8")
    print("wrote", path.relative_to(OUT.parent.parent))


# ---------------------------------------------------------------- shared pieces
DATA = "${__P(dataDir,../data)}"
JSON_HEADERS = headers("JSON content type", [("Content-Type", "application/json"), ("Accept", "application/json")])

HMAC_SCRIPT = r"""// Signed MOCK webhook (issue #33): X-Mock-Signature = hex(HMAC-SHA256(mockSecret, exact raw body)).
// Inputs (JMeter variables): paymentReference, webhookAmount, transactionId (optional), webhookStatus (default SUCCESS).
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
String secret = props.get("mockSecret")
if (secret == null || secret.isEmpty()) throw new IllegalStateException("Pass the MOCK webhook secret with -JmockSecret")
String reference = vars.get("paymentReference")
String status = vars.get("webhookStatus") ?: "SUCCESS"
String txn = vars.get("transactionId")
if (txn == null || txn.isEmpty() || txn == "NOT_FOUND") { txn = "PERF-TXN-" + UUID.randomUUID().toString(); vars.put("transactionId", txn) }
String body = '{"paymentReference":"' + reference + '","transactionId":"' + txn + '","amount":' + vars.get("webhookAmount") + ',"status":"' + status + '"}'
Mac mac = Mac.getInstance("HmacSHA256")
mac.init(new SecretKeySpec(secret.getBytes("UTF-8"), "HmacSHA256"))
vars.put("webhookBody", body)
vars.put("webhookSignature", mac.doFinal(body.getBytes("UTF-8")).encodeHex().toString())
"""


def mock_webhook_sampler(name="POST /webhooks/payments/mock (signed)", codes="200"):
    return http(name, "POST", "/api/v1/webhooks/payments/mock", "${webhookBody}", [
        jsr223("JSR223PreProcessor", "sign MOCK webhook (HMAC-SHA256)", HMAC_SCRIPT),
        headers("X-Mock-Signature", [("X-Mock-Signature", "${webhookSignature}")]),
        status_assert(codes)])


def login_sampler(name="POST /auth/login", before=()):
    return http(name, "POST", "/api/v1/auth/login", '{"email":"${loginEmail}","password":"${loginPassword}"}', list(before) + [
        json_extract("token", "$.data.accessToken", "NO_TOKEN"), status_assert("200")])


def bearer(token="${token}"):
    return headers("Bearer token", [("Authorization", "Bearer " + token)])


def kiosk_header():
    return headers("X-Kiosk-Key", [("X-Kiosk-Key", "${kioskKey}")])


def management_requests(admin):
    """What the screens of each role read. Staff sees no orders and only the stock of machines with own open work."""
    def get(name, path):
        return http("GET " + name, "GET", "/api/v1" + path, children=[status_assert("200")])

    shared = [
        get("/products (paged sorted)", "/products?page=${__Random(0,2)}&size=20&status=ACTIVE&sort=name,asc"),
        get("/machines (filter search)", "/machines?status=ACTIVE&search=PERF-0${__Random(0,9)}&size=20&sort=code,asc"),
        get("/machines/{id}", "/machines/${machineId}"),
        get("/notifications/me/unread-count", "/notifications/me/unread-count"),
    ]
    if not admin:
        return shared + [get("/work-orders/me", "/work-orders/me?size=20"), get("/product-batches", "/product-batches?size=20")]
    window = "createdFrom=${__timeShift(,,-P60D,,)}&createdTo=${__timeShift(,,PT1M,,)}"
    days = "from=${__timeShift(yyyy-MM-dd,,-P6D,,)}&to=${__time(yyyy-MM-dd,)}"
    return shared + [
        get("/dashboard/overview", "/dashboard/overview"),
        get("/reports/sales/summary (7 days)", "/reports/sales/summary?" + days),
        get("/inventory (machine filter)", "/inventory?machineId=${machineId}&size=20"),
        get("/machines/{id}/stock-map", "/machines/${machineId}/stock-map"),
        get("/orders (status + date range)", "/orders?status=COMPLETED&" + window + "&size=20&sort=createdAt,desc"),
        get("/orders (machine filter)", "/orders?machineId=${machineId}&size=20"),
        get("/payments", "/payments?status=SUCCESS&provider=MOCK&" + window + "&size=20"),
        get("/alerts", "/alerts?size=20"),
    ]


def admin_setup():
    """One administrator session for every ADMIN thread: a second login would end the first (issue #202)."""
    before = [jsr223("JSR223PreProcessor", "ADMIN credentials from -J properties",
                     'vars.put("loginEmail", props.get("adminEmail") ?: ""); vars.put("loginPassword", props.get("adminPassword") ?: "")')]
    login = login_sampler("POST /auth/login (setup)", before)
    login.children.append(jsr223("JSR223PostProcessor", "share the token", 'props.put("adminToken", vars.get("token") ?: "NO_TOKEN")'))
    return thread_group("setUp: administrator session", "1", "0", None, loops="1", children=[JSON_HEADERS, login], kind="SetupThreadGroup")


def management_group(name, threads, ramp, duration, admin, delay="0"):
    body = [csv("slots.csv", DATA + "/slots.csv", "machineId,slotId"), JSON_HEADERS]
    if not admin:
        # Every STAFF thread of the whole plan takes the next account, once: an account has one session only (issue #202).
        account = ('int n; synchronized (props) { n = (props.get("staff.next") ?: "0").toInteger() + 1; props.put("staff.next", String.valueOf(n)) }; '
                   'vars.put("loginEmail", String.format("perf-staff-%03d@example.invalid", n)); vars.put("loginPassword", props.get("staffPassword") ?: "")')
        body.append(once("login once per thread", [login_sampler(before=[jsr223("JSR223PreProcessor", "next STAFF account", account)])]))
    body += [simple("management requests (with token)", [bearer("${__P(adminToken)}" if admin else "${token}")] + management_requests(admin)),
             uniform_timer("${__P(mgmtThinkMin,2000)}", "${__P(mgmtThinkRange,3000)}")]
    return thread_group(name, threads, ramp, duration, delay=delay, children=body)


def purchase_flow(poll_max="${__P(pollMax,15)}"):
    """S3 transaction: catalog -> order -> payment -> signed webhook -> poll until PAID (cancel path for ~10 %)."""
    catalog = http("GET /kiosk/catalog", "GET", "/api/v1/kiosk/catalog", children=[
        json_extract("productId", "$.data.products[*].productId", "NONE", match="0"), status_assert("200")])
    order = http("POST /kiosk/orders", "POST", "/api/v1/kiosk/orders", '{"productId":"${productId}"}', children=[
        json_extract("orderId", "$.data.id", "NONE"), status_assert("201")])
    payment = http("POST /kiosk/orders/{id}/payments", "POST", "/api/v1/kiosk/orders/${orderId}/payments", children=[
        regex_extract("mockQr", r'"qrCode":"MOCK-QR\|([^|]+)\|([0-9.]+)"', "$1$|$2$", "NONE|0"),
        jsr223("JSR223PostProcessor", "split MOCK QR into reference and amount",
               'def parts = (vars.get("mockQr") ?: "NONE|0").split("\\\\|"); vars.put("paymentReference", parts[0]); vars.put("webhookAmount", parts.length > 1 ? parts[1] : "0"); vars.put("transactionId", ""); vars.put("orderStatus", "PENDING_PAYMENT"); vars.put("pollCount", "0")'),
        status_assert("201|200")])
    poll = http("GET /kiosk/orders/{id} (poll)", "GET", "/api/v1/kiosk/orders/${orderId}", children=[
        json_extract("orderStatus", "$.data.status", "UNKNOWN"),
        jsr223("JSR223PostProcessor", "count polls", 'vars.put("pollCount", String.valueOf((vars.get("pollCount") ?: "0").toInteger() + 1))'),
        status_assert("200")])
    paid_wait = while_ctrl("until PAID or later (max " + poll_max + " polls)",
                           '${__jexl3("${orderStatus}" == "PENDING_PAYMENT" && ${pollCount} < ' + poll_max + ')}',
                           [if_ctrl("wait 2 s between polls", '${__jexl3(${pollCount} > 0)}', [
                               E("TestAction", "TestActionGui", "TestAction", "pause 2 s",
                                 [i("ActionProcessor.action", 1), i("ActionProcessor.target", 0), s("ActionProcessor.duration", "${__P(pollIntervalMs,2000)}")])]),
                            poll])
    # Runs once after the poll loop; a failure here fails the enclosing transactions.
    verdict = jsr223("JSR223Sampler", "check: order PAID within the poll budget",
                     'String st = vars.get("orderStatus"); boolean ok = ["PAID","DISPENSING","COMPLETED"].contains(st); '
                     'SampleResult.setSuccessful(ok); SampleResult.setResponseCode(ok ? "200" : "500"); '
                     'SampleResult.setResponseMessage("status=" + st + " polls=" + vars.get("pollCount"))')
    purchase = transaction("Purchase (system path)", [
        catalog,
        if_ctrl("product available", '${__jexl3("${productId}" != "NONE")}', [
            order, payment,
            transaction("Webhook -> PAID visible to kiosk", [mock_webhook_sampler(), paid_wait, verdict]),
        ])])
    cancel = transaction("Purchase cancelled by customer", [
        http("GET /kiosk/catalog (cancel path)", "GET", "/api/v1/kiosk/catalog", children=[
            json_extract("productId", "$.data.products[*].productId", "NONE", match="0"), status_assert("200")]),
        if_ctrl("product available", '${__jexl3("${productId}" != "NONE")}', [
            http("POST /kiosk/orders (cancel path)", "POST", "/api/v1/kiosk/orders", '{"productId":"${productId}"}', children=[
                json_extract("orderId", "$.data.id", "NONE"), status_assert("201")]),
            http("POST /kiosk/orders/{id}/payments (cancel path)", "POST", "/api/v1/kiosk/orders/${orderId}/payments", children=[status_assert("201|200")]),
            http("POST /kiosk/orders/{id}/cancel", "POST", "/api/v1/kiosk/orders/${orderId}/cancel", children=[status_assert("200")])])])
    # A sampler (not a pre-processor): it must run exactly once per iteration, before the flow.
    choose = jsr223("JSR223Sampler", "setup: choose path (cancel ~10 %)",
                    'vars.put("cancelPath", (new Random().nextInt(100) < (props.get("cancelPercent") ?: "10").toInteger()) ? "true" : "false"); '
                    'vars.put("productId", "NONE"); SampleResult.setIgnore()')
    return [simple("kiosk flow (X-Kiosk-Key)", [
        kiosk_header(), choose,
        if_ctrl("normal purchase", '${__jexl3("${cancelPath}" == "false")}', [purchase]),
        if_ctrl("cancel path", '${__jexl3("${cancelPath}" == "true")}', [cancel])]),
        # Once per iteration (a timer at thread-group level would delay every sampler instead).
        E("TestAction", "TestActionGui", "TestAction", "customer leaves / next customer",
          [i("ActionProcessor.action", 1), i("ActionProcessor.target", 0), s("ActionProcessor.duration", "0")],
          [uniform_timer("${__P(kioskThinkMin,3000)}", "${__P(kioskThinkRange,5000)}", "pause between customers")])]


def purchase_group(name, threads, ramp, duration, delay="0"):
    # One CSV row per iteration across all threads: 1,000 machines rotate over the threads, so a machine serves one customer at a time.
    return thread_group(name, threads, ramp, duration, delay=delay,
                        children=[csv("machines.csv", DATA + "/machines.csv", "kioskMachineId,machineCode,kioskKey"), JSON_HEADERS] + purchase_flow())


# ---------------------------------------------------------------- plans
def fragments():
    write("fragments/login.jmx", test_plan("fragment holder: login", "Test fragment: management login. Inputs loginEmail/loginPassword; output token.", [], [
        fragment("Login (management JWT)", "Inputs: loginEmail, loginPassword. Output: token.", [login_sampler()])]))
    write("fragments/kiosk-auth.jmx", test_plan("fragment holder: kiosk auth", "Test fragment: kiosk identity check with X-Kiosk-Key.", [], [
        fragment("Kiosk auth (X-Kiosk-Key)", "Input: kioskKey. Output: kioskMachineCode.", [
            http("GET /kiosk/me", "GET", "/api/v1/kiosk/me", children=[kiosk_header(), json_extract("kioskMachineCode", "$.data.machineCode", "NONE"), status_assert("200")])])]))
    write("fragments/mock-webhook.jmx", test_plan("fragment holder: signed MOCK webhook", "Test fragment: signed MOCK webhook (HMAC-SHA256).", [], [
        fragment("Signed MOCK webhook", "Inputs: paymentReference, webhookAmount, transactionId (optional), webhookStatus (optional). Secret: -JmockSecret.",
                 [mock_webhook_sampler()])]))


def smoke():
    steps = [
        once("admin login + kiosk identity", [
            jsr223("JSR223PreProcessor", "ADMIN credentials from -J properties",
                   'vars.put("loginEmail", props.get("adminEmail") ?: ""); vars.put("loginPassword", props.get("adminPassword") ?: "")'),
            include("fragment: login", "fragments/login.jmx"),
            include("fragment: kiosk auth", "fragments/kiosk-auth.jmx")]),
        simple("management requests", [bearer()] + management_requests(admin=True)),
    ] + purchase_flow()
    write("fvm-smoke.jmx", test_plan("S1 Smoke", "S1: one thread for ${__P(duration,120)} s, every main request of the other plans. Pass = 0 errors.", [], [
        http_defaults(),
        thread_group("S1 smoke (1 thread)", "1", "0", "${__P(duration,120)}", children=[
            csv("machines.csv", DATA + "/machines.csv", "kioskMachineId,machineCode,kioskKey"),
            csv("slots.csv", DATA + "/slots.csv", "machineId,slotId"), JSON_HEADERS] + steps)]))


def management_load():
    write("fvm-management-load.jmx", test_plan("S2 Management API load", "S2 (NFR-P1): ADMIN/STAFF mix, login once per thread, think time 2-5 s.", [], [
        http_defaults(), admin_setup(),
        management_group("S2 STAFF", "${__P(staffThreads,45)}", "${__P(rampup,300)}", "${__P(duration,1500)}", admin=False),
        management_group("S2 ADMIN", "${__P(adminThreads,5)}", "${__P(rampup,300)}", "${__P(duration,1500)}", admin=True)]))


def kiosk_purchase():
    write("fvm-kiosk-purchase.jmx", test_plan("S3 Kiosk purchase flow", "S3 (NFR-P1, NFR-P2): each iteration = one customer on one machine; ~10 % cancel path.", [], [
        http_defaults(), purchase_group("S3 kiosks", "${__P(threads,100)}", "${__P(rampup,300)}", "${__P(duration,1500)}")]))


def contention():
    flow = [csv("contention.csv", DATA + "/contention.csv", "machineId,kioskKey,productId", recycle=True), JSON_HEADERS, kiosk_header(),
            http("POST /kiosk/orders (contention)", "POST", "/api/v1/kiosk/orders", '{"productId":"${productId}"}', children=[
                sync_timer("${__P(threads,20)}"), status_assert("201|409", "201 or 409 only (never 5xx)")])]
    write("fvm-contention.jmx", test_plan("S4 Reservation contention", "S4 (NFR-R1): N threads order the same product on the same machine at the same instant. "
              "Correctness is checked afterwards by scripts/checks_s4.py (a machine has one open order: exactly one 201).", [], [
        http_defaults(), thread_group("S4 burst", "${__P(threads,20)}", "0", None, loops="1", children=flow)]))


def webhook():
    setup = [csv("machines.csv", DATA + "/machines.csv", "kioskMachineId,machineCode,kioskKey", recycle=False, stop_thread=True), JSON_HEADERS, kiosk_header(),
             http("GET /kiosk/catalog (setup)", "GET", "/api/v1/kiosk/catalog", children=[json_extract("productId", "$.data.products[0].productId", "NONE"), status_assert("200")]),
             http("POST /kiosk/orders (setup)", "POST", "/api/v1/kiosk/orders", '{"productId":"${productId}"}', children=[json_extract("orderId", "$.data.id", "NONE"), status_assert("201")]),
             http("POST /kiosk/orders/{id}/payments (setup)", "POST", "/api/v1/kiosk/orders/${orderId}/payments", children=[
                 regex_extract("mockQr", r'"qrCode":"MOCK-QR\|([^|]+)\|([0-9.]+)"', "$1$|$2$", "NONE|0"),
                 jsr223("JSR223PostProcessor", "remember payment for the burst",
                        'int n = (props.get("s5.count") ?: "0").toInteger(); def p = vars.get("mockQr").split("\\\\|"); '
                        'props.put("s5.ref." + n, p[0]); props.put("s5.amount." + n, p[1]); props.put("s5.txn." + n, "PERF-S5-" + UUID.randomUUID()); '
                        'props.put("s5.count", String.valueOf(n + 1))'),
                 status_assert("201")])]
    burst = [JSON_HEADERS,
             jsr223("JSR223PreProcessor", "pick payment (each delivered 3 times)",
                    'int m = (props.get("s5.count") ?: "0").toInteger(); if (m == 0) throw new IllegalStateException("setUp created no payment"); '
                    'int k = ctx.getThreadNum() % m; vars.put("paymentReference", props.get("s5.ref." + k)); vars.put("webhookAmount", props.get("s5.amount." + k)); '
                    'vars.put("transactionId", props.get("s5.txn." + k)); vars.put("webhookStatus", "SUCCESS")'),
             http("POST /webhooks/payments/mock (burst)", "POST", "/api/v1/webhooks/payments/mock", "${webhookBody}", [
                 jsr223("JSR223PreProcessor", "sign MOCK webhook (HMAC-SHA256)", HMAC_SCRIPT),
                 headers("X-Mock-Signature", [("X-Mock-Signature", "${webhookSignature}")]),
                 sync_timer("${__P(deliveries,150)}"), uniform_timer("0", "${__P(jitterMs,300)}", "random ordering"),
                 status_assert("200", "200 for every delivery (no 5xx)")])]
    write("fvm-webhook.jmx", test_plan("S5 Webhook burst and duplicates",
                                       "S5 (NFR-R1): setUp creates M pending payments on M machines; then every webhook is delivered 3 times concurrently "
                                       "with random ordering. Correctness is checked afterwards by scripts/checks_s5.py.", [], [
        http_defaults(),
        thread_group("S5 setUp: M pending payments", "1", "0", None, loops="${__P(payments,50)}", children=setup, kind="SetupThreadGroup"),
        thread_group("S5 burst: 3 deliveries per payment", "${__P(deliveries,150)}", "0", None, loops="1", children=burst)]))


def stress():
    steps = int(4)
    children = [http_defaults(), admin_setup(),
                purchase_group("S7 kiosks base", "${__P(baseKiosk,100)}", "${__P(rampup,120)}", "${__P(totalSeconds,720)}"),
                management_group("S7 STAFF base", "${__P(baseStaff,45)}", "${__P(rampup,120)}", "${__P(totalSeconds,720)}", admin=False),
                management_group("S7 ADMIN base", "${__P(baseAdmin,5)}", "${__P(rampup,120)}", "${__P(totalSeconds,720)}", admin=True)]
    for k in range(1, steps + 1):
        delay = f"${{__intSum(${{__P(rampup,120)}},${{__jexl3({k}*${{__P(stepSeconds,120)}})}})}}"
        remaining = f"${{__jexl3(${{__P(totalSeconds,720)}} - ${{__P(rampup,120)}} - {k}*${{__P(stepSeconds,120)}})}}"
        children.append(purchase_group(f"S7 kiosks +25 % step {k}", "${__P(stepKiosk,25)}", "30", remaining, delay=delay))
        children.append(management_group(f"S7 STAFF +25 % step {k}", "${__P(stepStaff,13)}", "30", remaining, admin=False, delay=delay))
    write("fvm-stress.jmx", test_plan("S7 Stress / capacity",
                                      "S7: S2 + S3 mix (100 kiosks + 50 management), +25 % every stepSeconds up to 2x. Per-step p95/error are computed "
                                      "by scripts/analyze_results.py; the first step over p95 500 ms or 1 % errors is the capacity limit.", [], children))


def soak():
    write("fvm-soak.jmx", test_plan("S8 Soak", "S8: S2 + S3 at ~65 % of target for ${__P(duration,3600)} s (the simulated machines keep sending heartbeats and telemetry).", [], [
        http_defaults(), admin_setup(),
        purchase_group("S8 kiosks", "${__P(kioskThreads,65)}", "${__P(rampup,120)}", "${__P(duration,3600)}"),
        management_group("S8 STAFF", "${__P(staffThreads,30)}", "${__P(rampup,120)}", "${__P(duration,3600)}", admin=False),
        management_group("S8 ADMIN", "${__P(adminThreads,3)}", "${__P(rampup,120)}", "${__P(duration,3600)}", admin=True)]))


if __name__ == "__main__":
    fragments()
    smoke()
    management_load()
    kiosk_purchase()
    contention()
    webhook()
    stress()
    soak()
