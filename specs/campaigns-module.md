# Campañas y ofertas

El módulo **Campañas comerciales** permite crear promociones por producto, consultar su vigencia e iniciar una venta con el producto y el precio promocional cargados. El inicio muestra hasta tres ofertas vigentes y un acceso al resto. Desde la evolución del 2026-12-16 también permite simular y guardar planes de pago por producto sin modificar el catálogo.

## Recorrido de prueba con el usuario

1. Como administrador, abrir **Campañas comerciales → Nueva campaña**.
2. Cargar nombre, descripción opcional y fechas de inicio y fin. Ambas fechas están incluidas.
3. Buscar productos por código o descripción con el mismo selector visual de Ventas y Compras. **Mostrar más productos** amplía el listado sin cerrar el selector.
4. Elegir un precio fijo o porcentaje para una oferta simple, o activar **Simular efectivo, transferencia y planes de cuotas**. Para planes, seguir el recorrido de la evolución descrita más abajo. Crear la campaña.
5. Consultar campañas activas, futuras, vencidas, canceladas o todas. Revisar nombre, productos, precio normal de referencia, precio de oferta y fecha de finalización.
6. Como vendedor, abrir una oferta vigente desde Campañas o desde el inicio y pulsar **Crear venta**. Confirmar el cliente y la cantidad; el producto y el precio ya están cargados.
7. Confirmar la venta y verificar stock, total, referencia de campaña en el detalle e ingreso correspondiente en Finanzas. Reenviar la misma operación no debe duplicar la venta.
8. Cancelar una campaña y comprobar que impide nuevas ventas promocionales sin cambiar las ventas anteriores. Si venció o se canceló después de abrir el formulario, la confirmación debe rechazarse.

## Reglas de las ofertas simples y compatibilidad con la primera entrega

- Se admiten entre 1 y 100 productos distintos por campaña. Cada oferta tiene un precio positivo, inferior al precio minorista normal. Los porcentajes deben ser mayores que cero y menores que 100; los importes admiten dos decimales. El resultado porcentual se redondea a dos decimales.
- Se guardan el precio minorista de referencia, el precio promocional y los datos descriptivos del producto al crear la campaña. Cambiar después el catálogo no modifica estos precios ni la campaña modifica los precios del catálogo.
- La vigencia usa las fechas inclusivas y la zona horaria argentina configurada en la aplicación. Los estados se calculan a partir de las fechas y de la cancelación.
- Las ofertas son minoristas y de contado. Contado conserva los medios de cobro existentes; no significa exclusivamente efectivo. No se acumulan con financiación, planes manuales, ajustes automáticos ni descuentos adicionales.
- Una venta iniciada desde una oferta aplica esa oferta a su producto. Puede incorporar otros productos a precio normal. No combina diferentes ofertas en una misma venta. Puede haber campañas simultáneas y el usuario elige explícitamente cuál utilizar.
- La fecha de una venta promocional es la del día. El servidor vuelve a verificar vigencia, cancelación, producto, precio y stock al confirmar. La cancelación y la confirmación se coordinan mediante bloqueo transaccional de la campaña.
- Las ventas promocionales confirmadas conservan su campaña y precio de referencia; no se editan. Pueden anularse mediante el flujo existente, con restitución del stock. Cancelar una campaña no anula ventas.
- Las campañas no se editan ni eliminan en esta entrega: se cancelan y se crea una nueva cuando sea necesario. Si se elimina un producto sin ventas, permanece el historial descriptivo de su campaña, sin posibilidad de venderlo.
- Los borradores de venta promocional se guardan separados del borrador de venta común.

## Permisos y persistencia

La migración **V58__create_campaigns_and_sale_offer_trace.sql** incorpora campañas, productos promocionales, claves de idempotencia y referencias de oferta en los ítems de venta. No altera migraciones anteriores.

`CAMPAIGN_READ` se asigna inicialmente a todos los roles existentes para que puedan consultar ofertas. `CAMPAIGN_CREATE` y `CAMPAIGN_UPDATE` se asignan inicialmente a ADMIN. Los roles nuevos deben recibir los permisos que correspondan. Iniciar y confirmar una venta desde una oferta requiere además `SALES_CREATE`. Las mutaciones usan POST, autorización en servidor y CSRF.

Se mantienen las capas MVC, servicio, repositorio y modelo. Crear una campaña no mueve stock ni dinero; el efecto económico ocurre mediante Ventas y el resumen financiero existente.

## Verificación reproducible

Usar exclusivamente la base local desechable `maidav_purchases_test`, con usuario `purchases_test`, en `127.0.0.1:55439`, siguiendo la preparación de las entregas anteriores. No apuntar las pruebas a datos reales.

```powershell
$env:MAIDAV_PURCHASES_TEST_URL='jdbc:postgresql://127.0.0.1:55439/maidav_purchases_test'
$env:SPRING_DATASOURCE_URL=$env:MAIDAV_PURCHASES_TEST_URL
$env:SPRING_DATASOURCE_USERNAME='purchases_test'
$env:SPRING_DATASOURCE_PASSWORD=''
$env:SPRING_PROFILES_ACTIVE='purchases-test'
.\mvnw.cmd -o '-Dmaven.repo.local=.m2/repository' test
node --test src/test/browser/campaigns.test.cjs src/test/browser/finances.test.cjs src/test/browser/expenses.test.cjs src/test/browser/purchases.test.cjs src/test/browser/sales-catalog.test.cjs
```

Resultado del **2026-11-23**: **146 pruebas Java y 6 pruebas de navegador aprobadas**, sin fallos ni omisiones. Incluyen precios fijos y porcentuales, instantáneas, fechas, permisos, CSRF, venta por vendedor, stock, precio alterado, cancelación, vencimiento, reenvíos concurrentes, anulación e integración con Finanzas. Se aplicaron las 58 migraciones en PostgreSQL 18.3 temporal; no se ejecutó PostgreSQL 16, la versión objetivo documentada.

Las pruebas de navegador ejecutan JavaScript real en Edge sobre vistas generadas por Thymeleaf mediante MockMvc. Se revisaron capturas de formulario y detalle a 1440 y 390 px, sin desborde horizontal de página. No sustituyen una prueba completa contra el servidor desplegado. Evidencia local: `target/campaigns-final-tests.log`, `target/campaigns-browser-tests.log` y `target/campaigns-preview/`.

## Reversión y ajustes posteriores

La entrega incluye el módulo de campañas, los accesos del menú y del inicio y su integración en formulario, servicio y detalle de Ventas. Una retirada debe contemplar juntos esos componentes y conservar la información de las ventas ya confirmadas. Si V58 fue aplicada, conservarla y realizar cualquier cambio de esquema mediante una nueva migración.

La rentabilidad continúa sujeta a definir costos históricos y criterio de cálculo, como se documentó en Finanzas. La evolución siguiente incorpora financiación promocional; la combinación de ofertas y la edición de campañas quedan para entregas posteriores.

## Evolución: simulador comparativo y planes promocionales

**Fecha:** 2026-12-16. Basada en la maqueta HTML entregada por el cliente y su aclaración sobre el 26% y los costos. Cambios destinados a testing; no promover a master o producción sin confirmación explícita del cliente.

### Recorrido de prueba

1. En Nueva campaña, seleccionar un producto y activar **Simular efectivo, transferencia y planes de cuotas**.
2. Verificar el costo real y la base normal con IVA como referencias de solo lectura. Modificar la base para simular la oferta y comprobar que la columna Hoy permanece estable.
3. Revisar los planes normales propuestos desde la configuración vigente. Cambiar nombres, multiplicadores, frecuencias y cantidad de cuotas; agregar o quitar planes. Debe existir exactamente un plan de pago único.
4. Revisar efectivo, transferencia/débito y totales. La comparación avisa si el total de una oferta supera al normal; no lo prohíbe.
5. Guardar y abrir el detalle. Como administrador se muestran las bases de referencia y simulación. Como vendedor se muestran solamente los precios y condiciones comerciales.
6. Pulsar **Elegir plan y crear venta**, seleccionar cliente, cantidad y plan. Para contado elegir medio de cobro; para financiación elegir primer vencimiento. Confirmar.
7. Revisar la venta, el stock y, si corresponde, la cuenta y sus cuotas. Cobrar una cuota en efectivo dentro de término y comparar dinero recibido con reducción de deuda y con Finanzas.
8. Cancelar o dejar vencer la campaña antes de confirmar otra venta: el servidor debe rechazarla. Reenviar una operación ya confirmada debe devolver la misma venta sin duplicarla.

### Cálculo y límites

- La base de simulación incluye IVA. Se guarda únicamente dentro de la oferta, junto a la base normal y los importes normales de referencia. No modifica costo, IVA, precios del producto ni parámetros generales de la calculadora.
- Se permiten hasta 20 planes por producto, entre 1 y 365 cuotas por plan, con frecuencia diaria, semanal o mensual. Pago único tiene una sola cuota. Una cuota mensual sigue siendo una venta financiada.
- Cuota en efectivo = base simulada × multiplicador / cantidad, redondeada hacia arriba a $50. Cuota por transferencia/débito = cuota en efectivo × 1,26, redondeada hacia arriba a $50. Cada total es la suma exacta de sus cuotas, sin una última cuota diferente.
- Por ejemplo: base $500, multiplicador 2 y tres cuotas producen $350 en efectivo o $450 por transferencia por cuota; los totales son $1.050 y $1.350. El redondeo puede hacer que la diferencia final supere el 26% exacto.
- La columna Hoy conserva la lógica y configuración de la calculadora normal, incluidos sus multiplicadores independientes de contado y débito. La nueva regla del 26% se aplica a los nuevos planes de la oferta; no reescribe la calculadora general ni las ofertas simples anteriores.
- Para planes diarios se conserva la regla existente: se cobra la cuota normal financiada, sin beneficio por efectivo. Para semanales y mensuales se guarda explícitamente la cuota en efectivo, respetando las reglas actuales de cobro en término.
- La comparación normal es una instantánea de creación; los planes nuevos sin equivalente se identifican como tales. Cambios posteriores de catálogo o configuración no recalculan los precios promocionales guardados.
- Cada venta con plan corresponde a un producto promocional, con cantidad ajustable. No mezcla productos ni otros planes. Las ofertas simples conservan el formulario anterior y sus reglas.
- El servidor valida el plan elegido, pertenencia a la oferta, frecuencia, cantidad de cuotas, precio, vigencia, disponibilidad y stock. No acepta descuentos adicionales ni importes manuales proporcionados por el usuario. La cuenta se genera con los importes guardados del plan; la base simulada nunca reemplaza el costo real.
- Se conserva la validación existente de costo mínimo para el plan mensual largo. Una simulación no habilita vender un plan que esa validación rechace.
- Las ventas y campañas existentes se conservan. Cancelar no altera ventas anteriores; la anulación de la venta usa el circuito existente.

### Persistencia, verificación y reversión

La migración **V63__add_campaign_pricing_plans.sql** agrega planes, bases de referencia y simulación, y trazabilidad del plan en los ítems de venta. Permite comparar una financiación con su modalidad normal sin exigir que su total sea inferior al precio minorista de contado. El servicio conserva esa restricción para las ofertas simples. No se modifican migraciones anteriores.

La verificación usa PostgreSQL temporal local y las vistas Thymeleaf generadas mediante MockMvc. `CampaignIntegrationTest` cubre ambos tipos de oferta, creación desde formulario, precios, cuotas, cobros, Finanzas, rechazo de alteraciones, cancelación, reenvíos y anulación. `src/test/browser/campaigns.test.cjs` ejecuta el buscador, editor comparativo y selección de planes en Chromium/Edge. Las capturas incluyen escritorio de 1440 px y móvil de 390 px, con desplazamiento horizontal contenido dentro de la tabla comparativa.

Validación del 2026-12-16: suite general de **215 pruebas Java aprobadas**. Tras ajustar la precisión del IVA en la comparación se repitieron las **29 pruebas de Campañas**, todas aprobadas. La validación de navegador y JavaScript aprobó **14 pruebas**, ejecutadas en secuencia para evitar contención entre navegadores. Se revisaron las capturas de escritorio y móvil. PostgreSQL temporal utilizado: 18.3.

Evidencia local: `target/campaign-plans-final-tests.log`, `target/campaign-plans-focused-tests.log`, `target/campaign-plans-browser-sequential.log` y `target/campaigns-preview/plans-*.png`. No sustituye una prueba completa contra el servidor desplegado y la versión objetivo PostgreSQL 16.

La reversión funcional comprende los campos y clases de planes, cálculo promocional, editor, selector de venta y su integración en servicios/controladores y detalle de venta. Debe conservar el historial de los planes ya vendidos y las ofertas simples. Si V63 se aplicó, cualquier cambio de esquema debe realizarse mediante una nueva migración.
