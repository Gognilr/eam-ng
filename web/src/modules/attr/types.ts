export const attributeFieldTypes = [
  "TEXT",
  "TEXTAREA",
  "NUMBER",
  "INTEGER",
  "DATE",
  "DATETIME",
  "BOOLEAN",
  "ENUM",
  "DICT",
  "REF_EQUIPMENT",
  "REF_LOCATION",
  "REF_ORG",
  "REF_PERSON",
  "FILE",
] as const;

export type AttributeFieldType = (typeof attributeFieldTypes)[number];

export interface AttributeOption {
  code: string;
  name: string;
}

export interface AttributeSide {
  code: string;
  name: string;
}

export interface AttributeField {
  code: string;
  name: string;
  type: AttributeFieldType;
  required?: boolean;
  importable?: boolean;
  searchable?: boolean;
  listable?: boolean;
  multiple?: boolean;
  unit?: string;
  precision?: number;
  min?: number;
  max?: number;
  options?: AttributeOption[];
  dictType?: string;
  paired?: { sides: AttributeSide[] };
  group?: string;
  help?: string;
}

export interface AttributeGroup {
  code: string;
  name: string;
  sort?: number;
}

export interface AttributeContainer {
  code: string;
  name: string;
  fields: AttributeField[];
}

export interface AttributeDefinition extends Record<string, unknown> {
  groups?: AttributeGroup[];
  fields: AttributeField[];
  subtables?: AttributeContainer[];
  recordTypes?: AttributeContainer[];
  printLayout?: {
    templateCode?: string;
    sections?: Array<{ type: string; ref: string }>;
  };
}

export interface AttributePreviewEntry {
  path: string;
  label: string;
  section: string;
  field: AttributeField;
}

export function emptyAttributeDefinition(): AttributeDefinition {
  return { groups: [], fields: [], subtables: [], recordTypes: [] };
}

export function parseAttributeDefinition(value: unknown): AttributeDefinition {
  if (typeof value !== "object" || value === null || Array.isArray(value)) {
    return emptyAttributeDefinition();
  }
  const definition = value as Partial<AttributeDefinition>;
  return {
    ...definition,
    groups: Array.isArray(definition.groups) ? definition.groups : [],
    fields: Array.isArray(definition.fields) ? definition.fields : [],
    subtables: Array.isArray(definition.subtables) ? definition.subtables : [],
    recordTypes: Array.isArray(definition.recordTypes) ? definition.recordTypes : [],
  };
}

export function previewEntries(definition: AttributeDefinition): AttributePreviewEntry[] {
  const entries: AttributePreviewEntry[] = [];
  const groupNames = new Map((definition.groups ?? []).map((group) => [group.code, group.name]));
  const appendFields = (
    fields: AttributeField[],
    prefix: string,
    section: string,
    labelPrefix = "",
  ): void => {
    for (const field of fields) {
      const label = labelPrefix ? `${labelPrefix} · ${field.name}` : field.name;
      if (field.paired?.sides.length) {
        for (const side of field.paired.sides) {
          entries.push({
            path: `${prefix}${field.code}.${side.code}`,
            label: `${label} · ${side.name}`,
            section,
            field: { ...field, paired: undefined },
          });
        }
      } else {
        entries.push({ path: `${prefix}${field.code}`, label, section, field });
      }
    }
  };

  const groupedFields = new Map<string, AttributeField[]>();
  for (const field of definition.fields) {
    const groupCode = field.group ?? "";
    const group = groupedFields.get(groupCode) ?? [];
    group.push(field);
    groupedFields.set(groupCode, group);
  }
  for (const [groupCode, fields] of groupedFields) {
    appendFields(fields, "", groupNames.get(groupCode) ?? "基本属性");
  }
  for (const subtable of definition.subtables ?? []) {
    appendFields(subtable.fields, `${subtable.code}[].`, subtable.name, subtable.name);
  }
  for (const recordType of definition.recordTypes ?? []) {
    appendFields(
      recordType.fields,
      `records.${recordType.code}.`,
      recordType.name,
      recordType.name,
    );
  }
  return entries;
}
