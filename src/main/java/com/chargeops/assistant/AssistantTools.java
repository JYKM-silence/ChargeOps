package com.chargeops.assistant;

import com.chargeops.analytics.AnalyticsQuery;
import com.chargeops.analytics.AnalyticsQuestionParser;
import com.chargeops.analytics.AnalyticsService;
import com.chargeops.dto.ChargerPageQueryDTO;
import com.chargeops.dto.MaintenanceTicketPageQueryDTO;
import com.chargeops.entity.ChargerAlarm;
import com.chargeops.enumeration.ChargerStatus;
import com.chargeops.enumeration.ConnectorStatus;
import com.chargeops.enumeration.TicketStatus;
import com.chargeops.exception.NotFoundException;
import com.chargeops.exception.ParamErrorException;
import com.chargeops.mapper.ChargerAlarmMapper;
import com.chargeops.mapper.ChargerMapper;
import com.chargeops.mapper.ConnectorMapper;
import com.chargeops.mapper.StationMapper;
import com.chargeops.service.AiTicketDraftService.Proposal;
import com.chargeops.service.ChargerService;
import com.chargeops.service.MaintenanceTicketService;
import com.chargeops.vo.ChargerVO;
import com.chargeops.vo.MaintenanceTicketVO;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.ai.util.json.schema.JsonSchemaGenerator;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

@Component
@RequiredArgsConstructor
class AssistantTools {

    private static final int SAMPLE_SIZE = 8;
    private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,17}");
    private static final Map<Class<?>, String> TOOL_SCHEMAS = Map.of(
            DeviceRef.class, schema(DeviceRef.class),
            DeviceFilter.class, schema(DeviceFilter.class),
            TicketFilter.class, schema(TicketFilter.class),
            GuidanceQuery.class, schema(GuidanceQuery.class),
            DraftInput.class, schema(DraftInput.class, "chargerId", "title", "content"));

    private final AnalyticsQuestionParser parser;
    private final AnalyticsService analytics;
    private final ChargerService chargers;
    private final ChargerMapper chargerMapper;
    private final StationMapper stations;
    private final ConnectorMapper connectors;
    private final ChargerAlarmMapper alarms;
    private final MaintenanceTicketService tickets;
    private final OpsGuidance guidance;

    Turn start(List<String> referenceQuestions, Set<Long> previousDevices, AnalyticsQuery.PaymentScope paymentScope,
               LocalDate today) {
        return new Turn(referenceQuestions, previousDevices, paymentScope, today);
    }

    /** 工具结果和建单提议只属于本轮请求。 */
    final class Turn {
        final List<AnalyticsService.Report> reports = new ArrayList<>();
        final List<DeviceResult> devices = new ArrayList<>();
        final List<TicketResult> ticketResults = new ArrayList<>();
        final List<OpsGuidance.Reference> references = new ArrayList<>();
        private final Map<Long, Device> inspected = new HashMap<>();
        private final List<String> referenceQuestions;
        private final Set<Long> previousDevices;
        private final AnalyticsQuery.PaymentScope paymentScope;
        private final LocalDate today;
        Proposal proposal;

        private Turn(List<String> referenceQuestions, Set<Long> previousDevices, AnalyticsQuery.PaymentScope paymentScope,
                     LocalDate today) {
            this.referenceQuestions = referenceQuestions;
            this.previousDevices = previousDevices;
            this.paymentScope = paymentScope;
            this.today = today;
        }

        List<ToolCallback> callbacks() {
            var query = FunctionToolCallback.builder("query_analytics", this::queryAnalytics)
                    .description("查询订单量、充电量、实收金额和退款金额，数据按选定支付口径汇总。\n"
                            + AnalyticsQuestionParser.QUERY_RULES)
                    .inputType(AnalyticsQuestionParser.ModelQuery.class)
                    .inputSchema(AnalyticsQuestionParser.querySchema()).build();
            return List.of(query,
                    tool("inspect_device", "核对一台设备，返回心跳、充电枪和告警。chargerId 填明确的桩 ID 或查询列表中的 ID。reference 填完整桩名或设备编号，数字设备编号也属于 reference。两者只填一个。",
                            DeviceRef.class, this::inspectDevice),
                    tool("list_devices", "查看设备数量和最近列表。station 可为完整站名或 ID，status 可选。不填筛选则跨站查询。",
                            DeviceFilter.class, this::listDevices),
                    tool("list_tickets", "查询工单状态、数量和最近列表。工单状态 PENDING 待处理、PROCESSING 处理中、DONE 已完成。可按完整工单号、桩 ID、站点或联动告警码筛选。",
                            TicketFilter.class, this::listTickets),
                    tool("lookup_guidance", "按系统出现的故障码查含义和可能原因，或按 topic 查离线、充电中断、工单和报表操作说明。",
                            GuidanceQuery.class, this::lookupGuidance),
                    tool("propose_ticket", "员工本轮明确请求起草工单，且本轮已核对该设备时调用。标题不超过 50 字，正文写现象、依据和建议。alarmId 可省略或填本轮该设备的告警 ID。返回的是草稿提议。",
                            DraftInput.class, this::proposeTicket));
        }

        boolean hasEvidence() {
            return !reports.isEmpty() || !devices.isEmpty() || !ticketResults.isEmpty() || !references.isEmpty();
        }

        private Object queryAnalytics(AnalyticsQuestionParser.ModelQuery fields) {
            var question = parser.resolve(referenceQuestions, paymentScope, fields, today);
            if (question.query() == null) return question.clarification();
            var report = analytics.report(question.query());
            reports.add(report);
            // 完整报表回管理端。模型归纳时只收取有限行且知道完整行数。
            int end = Math.min(20, report.rows().size());
            return new ReportPreview(report.query(), report.stationName(), report.rows().size(), report.rows().subList(0, end));
        }

        private Object inspectDevice(DeviceRef request) {
            var reference = request.reference();
            var requestedId = request.chargerId();
            if ((reference == null) == (requestedId == null)) {
                return "请给出充电桩 ID、完整桩名或设备编号。";
            }
            Long id = null;
            if (requestedId != null && requestedId > 0) {
                boolean inList = devices.stream().flatMap(result -> result.rows().stream())
                        .anyMatch(device -> device.id() == requestedId);
                if (inList || previousDevices.contains(requestedId) || mentionsChargerId(requestedId)) id = requestedId;
            } else if (reference != null) {
                String exact = reference.strip();
                if (exact.isEmpty() || exact.length() > 80 || referenceQuestions.stream().noneMatch(text -> text.contains(exact))) {
                    return "请提供完整桩名或设备编号。";
                }
                var matches = chargerMapper.findIdsByReference(exact);
                if (matches.size() > 1) return "该设备引用有多个匹配，请使用桩 ID。";
                if (!matches.isEmpty()) id = matches.getFirst();
            }
            if (id == null) return "没有确认到设备，请给出完整桩名、设备编号或桩 ID。";
            ChargerVO charger;
            try {
                charger = chargers.getById(id);
            } catch (NotFoundException e) {
                return "系统未找到该充电桩，请核对设备编号或桩 ID。";
            }
            var saved = inspected.get(id);
            if (saved != null) return saved;
            var guns = connectors.listByChargerId(id).stream().limit(SAMPLE_SIZE)
                    .map(gun -> new Gun(gun.getGunNo(), gunStatus(gun.getStatus()))).toList();
            var recent = alarms.listRecentByChargerId(id, SAMPLE_SIZE).stream().map(Alarm::from).toList();
            var device = Device.from(charger, guns, recent);
            inspected.put(id, device);
            devices.add(new DeviceResult("设备详情", 1, List.of(device)));
            return device;
        }

        private boolean mentionsChargerId(long id) {
            var pattern = Pattern.compile("(?i)(?:(?:充电桩|桩)\\s*(?:id\\s*)?[:：#为是]?\\s*" + id
                    + "(?![0-9-]|\\s*[年月日天])|(?<![0-9])" + id + "\\s*号\\s*(?:充电桩|桩))");
            return referenceQuestions.stream().anyMatch(text -> pattern.matcher(text).find());
        }

        private DeviceResult listDevices(DeviceFilter request) {
            var query = new ChargerPageQueryDTO();
            query.setPageSize(SAMPLE_SIZE);
            var station = stationId(request.station());
            query.setStationId(station);
            if (request.status() != null) query.setStatus(request.status().getCode());
            var page = chargers.page(query);
            String label = (station == null ? "全部站点" : "站点 #" + station) + " · "
                    + (request.status() == null ? "全部设备" : request.status().getLabel() + "设备");
            var result = new DeviceResult(label, page.getTotal(), page.getRecords().stream()
                    .map(row -> Device.from((ChargerVO) row, List.of(), List.of())).toList());
            devices.add(result);
            return result;
        }

        private TicketResult listTickets(TicketFilter request) {
            var query = new MaintenanceTicketPageQueryDTO();
            query.setPageSize(SAMPLE_SIZE);
            query.setStationId(stationId(request.station()));
            if (request.chargerId() != null && request.chargerId() < 1) {
                throw new ParamErrorException("请提供有效的桩 ID。");
            }
            query.setChargerId(request.chargerId());
            query.setTicketNo(filterValue(request.ticketNo(), "工单号"));
            query.setAlarmCode(filterValue(request.alarmCode(), "故障码"));
            if (request.status() != null) query.setStatus(request.status().getCode());
            var page = tickets.page(query);
            var result = new TicketResult(request.status() == null ? "工单记录" : request.status().getLabel() + "工单",
                    page.getTotal(), page.getRecords().stream().map(row -> Ticket.from((MaintenanceTicketVO) row)).toList());
            ticketResults.add(result);
            return result;
        }

        private Object lookupGuidance(GuidanceQuery request) {
            var found = guidance.find(request.alarmCode(), request.topic());
            if (found == null) return "没有找到对应说明，请核对故障码或补充运维主题。";
            if (!references.contains(found)) references.add(found);
            return found;
        }

        private String proposeTicket(DraftInput request) {
            if (proposal != null) return "本轮已有一份待核对草稿。";
            var device = request.chargerId() == null ? null : inspected.get(request.chargerId());
            if (device == null) return "先核对该充电桩的状态和最近告警，再拟工单。";
            var title = request.title() == null ? "" : request.title().strip();
            var content = request.content() == null ? "" : request.content().strip();
            if (title.isEmpty() || title.length() > 50 || content.isEmpty() || content.length() > 4000) {
                return "请给出标题（1 至 50 字）和正文（1 至 4000 字）。";
            }
            var alarmId = request.alarmId();
            if (alarmId != null && device.alarms().stream().noneMatch(alarm -> alarmId.equals(alarm.id()))) {
                return "该告警未经核对或与设备不匹配，请选择当前设备的告警或省略告警 ID。";
            }
            proposal = new Proposal(device.id(), device.stationId(), device.name(), alarmId, title, content);
            return "工单草稿已就绪，员工可在管理端核对并确认创建。";
        }

        private Long stationId(String raw) {
            if (raw == null) return null;
            String station = raw.strip();
            if (station.isEmpty() || station.length() > 100) throw new ParamErrorException("请提供完整站名或站点 ID。");
            if (ID.matcher(station).matches()) {
                long id = Long.parseLong(station);
                if (stations.getById(id) != null) return id;
            } else {
                var ids = stations.findIdsByExactName(station);
                if (ids.size() == 1) return ids.getFirst();
                if (ids.size() > 1) throw new ParamErrorException("站名重复，请提供站点 ID。");
            }
            throw new ParamErrorException("未找到该站点，请核对完整站名或站点 ID。");
        }
    }

    private static String filterValue(String raw, String label) {
        if (raw == null) return null;
        String value = raw.strip();
        if (value.isEmpty() || value.length() > 32) throw new ParamErrorException("请提供有效的" + label + "。");
        return value.toUpperCase(Locale.ROOT);
    }

    private static String gunStatus(Integer status) {
        try {
            return ConnectorStatus.of(status).getLabel();
        } catch (ParamErrorException e) {
            return "未知";
        }
    }

    private static <I> ToolCallback tool(String name, String description, Class<I> type, Function<I, ?> function) {
        return FunctionToolCallback.builder(name, function).description(description).inputType(type)
                .inputSchema(TOOL_SCHEMAS.get(type)).build();
    }

    private static String schema(Class<?> type, String... required) {
        var schema = (ObjectNode) JsonMapper.builder().build().readTree(JsonSchemaGenerator.generateForType(type));
        schema.remove("required");
        if (required.length > 0) {
            var names = schema.putArray("required");
            for (String name : required) names.add(name);
        }
        return schema.toString();
    }

    record DeviceRef(Long chargerId, String reference) {}
    record DeviceFilter(String station, ChargerStatus status) {}
    record TicketFilter(String station, Long chargerId, String ticketNo, TicketStatus status, String alarmCode) {}
    record GuidanceQuery(String alarmCode, OpsGuidance.Topic topic) {}
    record DraftInput(Long chargerId, Long alarmId, String title, String content) {}
    record ReportPreview(AnalyticsQuery query, String stationName, int rowCount, List<AnalyticsService.Row> rows) {}
    record DeviceResult(String title, long total, List<Device> rows) {}
    record Device(long id, Long stationId, String stationName, String deviceNo, String name, String status,
                  LocalDateTime lastHeartbeat, List<Gun> guns, List<Alarm> alarms) {
        static Device from(ChargerVO charger, List<Gun> guns, List<Alarm> alarms) {
            return new Device(charger.getId(), charger.getStationId(), charger.getStationName(), charger.getDeviceNo(),
                    charger.getName(), charger.getStatusLabel(), charger.getLastHeartbeatTime(), guns, alarms);
        }
    }
    record Gun(String no, String status) {}
    record Alarm(Long id, String code, Integer level, boolean recovered, LocalDateTime at) {
        static Alarm from(ChargerAlarm alarm) {
            return new Alarm(alarm.getId(), alarm.getAlarmCode(), alarm.getAlarmLevel(),
                    Integer.valueOf(1).equals(alarm.getStatus()), alarm.getAlarmTime());
        }
    }
    record TicketResult(String title, long total, List<Ticket> rows) {}
    record Ticket(String ticketNo, String title, String status, String chargerName, Long alarmId, LocalDateTime createdAt) {
        static Ticket from(MaintenanceTicketVO ticket) {
            return new Ticket(ticket.getTicketNo(), ticket.getTitle(), ticket.getStatusLabel(),
                    ticket.getChargerName(), ticket.getAlarmId(), ticket.getCreateTime());
        }
    }
}
