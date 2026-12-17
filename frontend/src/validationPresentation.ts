export function validationPresentation(code: string) {
  const value = code.toLowerCase();
  if (
    /(capital|case|whitespace|space|row_order|column|metadata|feed_info|url|language)/.test(
      value,
    )
  )
    return { technical: true, title: "Qualidade de apresentação e metadados" };
  if (
    /(expired|expiration|calendar.*date|feed.*date|service.*date)/.test(value)
  )
    return {
      technical: false,
      title: "Verificar validade dos calendários e cobertura de serviço",
    };
  if (/(stop.*(no|without).*time|unused_stop|stop_without)/.test(value))
    return {
      technical: false,
      title: "Paragens sem horários ou serviço associado",
    };
  if (
    /(speed|travel.*time|time.*travel|fast|slow|departure.*arrival|increasing_time)/.test(
      value,
    )
  )
    return {
      technical: false,
      title: "Horários ou tempos de viagem potencialmente anómalos",
    };
  if (
    /(shape|geometry|geometr|distance|stop.*(far|order)|point.*sequence)/.test(
      value,
    )
  )
    return {
      technical: false,
      title: "Verificar geometria, distâncias e ordem das paragens",
    };
  if (/(service|calendar|trip.*stop)/.test(value))
    return {
      technical: false,
      title: "Verificar cobertura e disponibilidade de serviço",
    };
  return { technical: false, title: "" };
}
