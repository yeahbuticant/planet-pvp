package planetpvp.host;

import java.util.*;
import mindustry.game.Team;
import planetpvp.Deployment;
import static mindustry.Vars.*;

/** A paid launch belongs to one authenticated player. Unused launches return via freight. */
final class Flights {
    static String uuid(String wire) {
        byte[] bytes = Base64.getDecoder().decode(wire);
        return Base64.getEncoder().encodeToString(Arrays.copyOf(bytes, 8));
    }

    static String reserve(Campaign.Data d, Team team, String source, String dest, String uuid) {
        return reserve(d, team, source, dest, uuid, null);
    }

    static String reserve(Campaign.Data d, Team team, String source, String dest, String uuid, String payload) {
        String name = d.name(team.id);
        if (name == null || team.core() == null || !d.frontier(name, source).contains(dest))
            return "请从符合发射条件的己方区块出发";
        String field = "flight." + name + "." + dest;
        if (d.p.containsKey(field)) return "本阵营已有前往该区块的核心";
        var sector = state.rules.planet.sectors.get(Integer.parseInt(dest.split("-")[1]));
        Deployment.Plan plan;
        try {
            plan = payload == null ? Deployment.basic(sector) : Deployment.decode(payload);
            if (!plan.valid(sector, Territory.best(team), c -> Technology.knows(d, name, c)))
                return "蓝图或物资不符合本阵营的发射条件，请检查科技、核心等级和载荷";
        } catch (RuntimeException invalid) {
            return "无法读取核心蓝图或物资清单";
        }
        var cost = plan.cost();
        var stock = team.core().items;
        if (!stock.has(cost)) return "发射所需的核心物资不足";
        var ticket = new StringJoiner(",");
        ticket.add(uuid).add(source).add("" + (System.currentTimeMillis() + 90000));
        for (var stack : cost) ticket.add(stack.item.name + "=" + stack.amount);
        stock.remove(cost);
        d.p.setProperty(field, ticket.toString());
        d.p.setProperty("plan." + field, plan.encode());
        return "";
    }

    static boolean valid(Campaign.Data d, String name, String dest, String uuid) {
        var fields = d.p.getProperty("flight." + name + "." + dest, "").split(",");
        return fields.length >= 3 && fields[0].equals(uuid) && Long.parseLong(fields[2]) >= System.currentTimeMillis()
            && d.frontier(name, fields[1]).contains(dest);
    }

    static String arrive(Campaign.Data d, String name, String dest, boolean landing, String uuid) {
        if (d.owns(name, dest)) return Territory.enter(d, name, dest, false);
        if (!landing || !valid(d, name, dest, uuid)) return "核心发射许可已失效";
        String field = "flight." + name + "." + dest;
        String payload = d.p.getProperty("plan." + field);
        Deployment.Plan plan;
        try {
            plan = payload == null ? null : Deployment.decode(payload);
        } catch (RuntimeException invalid) {
            refund(d, field);
            return "核心蓝图损坏，物资已退回发射区块";
        }
        String error = Territory.enter(d, name, dest, true, plan);
        if (error == null) {
            d.p.remove(field);
            d.p.remove("plan." + field);
        } else refund(d, field);
        return error;
    }

    static void expire(Campaign.Data d, long now) {
        for (String field : d.p.stringPropertyNames())
            if (field.startsWith("flight.") && Long.parseLong(d.p.getProperty(field).split(",")[2]) < now)
                refund(d, field);
    }

    private static void refund(Campaign.Data d, String field) {
        String[] ticket = d.p.getProperty(field).split(",");
        String team = field.split("\\.")[1];
        for (int i = 3; i < ticket.length; i++) {
            String[] item = ticket[i].split("=");
            String key = "cargo." + team + "." + ticket[1] + "." + item[0];
            d.p.setProperty(key, "" + (Long.parseLong(d.p.getProperty(key, "0")) + Integer.parseInt(item[1])));
        }
        d.p.remove(field);
        d.p.remove("plan." + field);
    }
}
