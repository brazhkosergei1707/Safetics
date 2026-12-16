/** Позиція з номерами: варіант списку позицій з ознакою serial. */
export type SerialItemOption = { value: string; label: string; serial?: boolean }

export const isSerial = (options: SerialItemOption[], itemId?: string) => !!itemId && options.some((o) => o.value === itemId && o.serial)
