package duocuc.cl.rodrigo.carnivariokafkaadmin.config;

import java.util.Set;

public final class KafkaNames {
    public static final String PEDIDOS = "carnivario.pedidos";
    public static final String PEDIDOS_DLT = "carnivario.pedidos.dlt";
    public static final String RESTOCK_REQUESTED = "restock.requested";
    public static final String RESTOCK_CANCELLED = "restock.cancelled";
    public static final String PLANT_LISTED = "plant.listed";
    public static final String RESTOCK_NOTIFICATION_DUE = "restock.notification.due";

    public static final Set<String> APPLICATION_TOPICS = Set.of(
            PEDIDOS, PEDIDOS_DLT, RESTOCK_REQUESTED, RESTOCK_CANCELLED,
            PLANT_LISTED, RESTOCK_NOTIFICATION_DUE);

    private KafkaNames() { }
}
