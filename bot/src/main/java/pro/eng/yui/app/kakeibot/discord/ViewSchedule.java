package pro.eng.yui.app.kakeibot.discord;

import java.math.BigInteger;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Collectors;

import pro.eng.yui.app.kakeibot.discord.PlanInteractions.Occurrence;
import pro.eng.yui.app.kakeibot.domain.model.Plan;

final class ViewSchedule {
    private static final int MESSAGE_LENGTH = 1950;

    private ViewSchedule() {}

    static List<String> messages(LocalDate today, BigInteger cashToday, Collection<Plan> plans) {
        LocalDate through = today.plusMonths(1);
        var byDay = plans.stream()
                .flatMap(plan -> PlanInteractions.occurrences(plan, today, through))
                .sorted(Comparator.comparing(occurrence -> occurrence.plan().id()))
                .collect(Collectors.groupingBy(Occurrence::date, TreeMap::new, Collectors.toList()));
        var lines = new ArrayList<String>();
        lines.add("**今後1か月の予定**  " + today + " 〜 " + through);
        lines.add("現金・預金の合計（当日の記帳分まで） " + JournalInteractions.yen(cashToday));
        if (byDay.isEmpty()) {
            lines.add("期間内の入金・支払予定はありません。");
        } else {
            BigInteger projected = cashToday;
            boolean unknownPayment = false;
            for (var day : byDay.entrySet()) {
                lines.add("");
                for (Occurrence occurrence : day.getValue()) {
                    Plan plan = occurrence.plan();
                    boolean incoming = plan.type() == Plan.Type.IN;
                    long amount = plan.details().amount();
                    lines.add((incoming ? "入金予定  " : "支払予定  ") + PlanInteractions.describe(plan, occurrence.date()));
                    if (incoming) {
                        projected = projected.add(BigInteger.valueOf(amount));
                    } else if (!plan.paidOn(occurrence.date())) {
                        if (amount == 0) {
                            unknownPayment = true;
                        } else {
                            projected = projected.subtract(BigInteger.valueOf(amount));
                        }
                    }
                }
                lines.add(day.getKey() + " の現預金見込み  "
                        + (unknownPayment ? "算出不可（支払予定の金額が未登録）" : JournalInteractions.yen(projected)));
            }
        }
        var messages = new ArrayList<String>();
        var message = new StringBuilder();
        for (String line : lines) {
            if (message.length() + 1 + line.length() > MESSAGE_LENGTH) {
                messages.add(message.toString().stripTrailing());
                message.setLength(0);
            }
            if (!message.isEmpty()) {
                message.append('\n');
            }
            message.append(line);
        }
        messages.add(message.toString());
        return messages;
    }
}
