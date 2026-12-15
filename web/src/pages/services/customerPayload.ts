/** Префікс значення поля «Замовник»: новий замовник за назвою. */
export const NEW_CUSTOMER = 'new:'

/** Значення поля → запит: наявний замовник або «новий за назвою». */
export function customerPayload(value: string | undefined): { customerId?: string; newCustomerName?: string } {
  if (value?.startsWith(NEW_CUSTOMER)) return { newCustomerName: value.slice(NEW_CUSTOMER.length) }
  return { customerId: value }
}
