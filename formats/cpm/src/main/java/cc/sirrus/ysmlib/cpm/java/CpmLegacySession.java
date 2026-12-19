package cc.sirrus.ysmlib.cpm.java;

import cc.sirrus.ysmlib.cpm.*;
import java.util.*;

/** Stateful legacy tickVars/variables session. One instance belongs to one model/preview. */
public final class CpmLegacySession {
    private final CpmDocument.Legacy source;
    private final Map<String,Double> values = new LinkedHashMap<>();
    private final Map<String,Double> previous = new LinkedHashMap<>();
    private final Map<String,Boolean> bools = new LinkedHashMap<>();
    public CpmLegacySession(CpmDocument.Legacy source) {
        this.source=Objects.requireNonNull(source);
        var tick=object(source.source().fields().get("tickVars"));
        if(tick!=null) for(var e:tick.fields().entrySet()) {
            var a=array(e.getValue()); if(a==null||a.values().size()<2) continue;
            boolean bool=a.values().get(0) instanceof CpmValue.StringValue s
                    && (s.value().equalsIgnoreCase("boolean") || s.value().equalsIgnoreCase("bool"));
            if(bool) bools.put(e.getKey(), truth(a.values().get(1),false)); else values.put(e.getKey(),number(a.values().get(1),0,values));
        }
    }
    public Map<String,Double> tick(Map<String,Double> inputs) {
        return Map.copyOf(sample(inputs, true));
    }

    /** Refresh render inputs every sample; only advance persistent variables on a logical tick. */
    Map<String,Double> sample(Map<String,Double> inputs, boolean advance) {
        var context = new LinkedHashMap<String,Double>();
        if (inputs != null) context.putAll(inputs);
        values.forEach((name, value) -> bind(context, name, value));
        bools.forEach((name, value) -> bind(context, name, value ? 1d : 0d));
        var vars = object(source.source().fields().get("variables"));
        if (vars != null) vars.fields().forEach((key, expr) -> context.put(key, number(expr, 0, context)));
        var tick = object(source.source().fields().get("tickVars"));
        if (advance && tick != null) for (var entry : tick.fields().entrySet()) {
            var definition = array(entry.getValue());
            if (definition == null || definition.values().size() < 3) continue;
            String name = entry.getKey();
            boolean flag = bools.containsKey(name);
            previous.put(name, flag ? (bools.get(name) ? 1d : 0d) : values.getOrDefault(name, 0d));
            double next = number(definition.values().get(2), 0, context);
            if (flag) {
                next = next != 0 ? 1d : 0d;
                bools.put(name, next != 0);
            } else values.put(name, next);
            bind(context, name, next);
        }
        return context;
    }

    private void bind(Map<String,Double> context, String name, double value) {
        context.put(name, value);
        context.put("tvl." + name, previous.getOrDefault(name, value));
        context.put("tvc." + name, value);
        context.put("tvp." + name, value);
    }

    public Map<String,Double> values(){var out=new LinkedHashMap<>(values);bools.forEach((k,v)->out.put(k,v?1d:0d));return Map.copyOf(out);}
    private static CpmValue.ObjectValue object(CpmValue v){return v instanceof CpmValue.ObjectValue o?o:null;}
    private static CpmValue.ArrayValue array(CpmValue v){return v instanceof CpmValue.ArrayValue a?a:null;}
    private static double number(CpmValue v,double fallback,Map<String,Double> c){if(v instanceof CpmValue.NumberValue n)return Double.parseDouble(n.value());if(v instanceof CpmValue.BooleanValue b)return b.value()?1:0;if(v instanceof CpmValue.StringValue s)try{return CpmExpressionEvaluator.evaluate(s.value(),c);}catch(RuntimeException ignored){}return fallback;}
    private static boolean truth(CpmValue v,boolean fallback){if(v instanceof CpmValue.BooleanValue b)return b.value();if(v instanceof CpmValue.NumberValue n)return Double.parseDouble(n.value())!=0;if(v instanceof CpmValue.StringValue s)return Boolean.parseBoolean(s.value());return fallback;}
}
