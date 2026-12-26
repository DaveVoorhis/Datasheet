/**
 * @file JSDoc type contracts for the Forms runtime and designer modules.
 * These types mirror the server JSON model (FormDef, TableSchema) and prepare
 * the forms UI layer for incremental TypeScript adoption.
 */

/**
 * @typedef {Object} FormTrack
 * @property {number} size
 * @property {"FR"|"PX"|"PERCENT"|"AUTO"} unit
 * @property {boolean} [resizable]
 */

/**
 * @typedef {Object} FormLookupSpec
 * @property {"AUTO"|"NONE"|"STATIC"|"TABLE"|"CODE"} sourceType
 * @property {boolean} [allowCustomValue]
 * @property {Array<string|{value: any, label?: string}>} [staticOptions]
 * @property {string|null} [targetDatasourceId]
 * @property {string|null} [targetTable]
 * @property {string|null} [valueColumn]
 * @property {string[]} [displayColumns]
 * @property {string|null} [pluginName]
 * @property {string|null} [runtime]
 * @property {string|null} [gitRepo]
 * @property {string|null} [gitCommitHash]
 */

/**
 * @typedef {Object} FormWidgetValidation
 * @property {number|null} [minLength]
 * @property {number|null} [maxLength]
 * @property {number|null} [min]
 * @property {number|null} [max]
 * @property {number|null} [step]
 * @property {string|null} [pattern]
 * @property {string|null} [customType]
 * @property {string|null} [message]
 */

/**
 * @typedef {Object} FormWidget
 * @property {string} type
 * @property {string|null} [widgetId]
 * @property {string|null} [label]
 * @property {string|null} [fieldName]
 * @property {string|null} [placeholder]
 * @property {any} [defaultValue]
 * @property {boolean} [required]
 * @property {boolean} [readOnly]
 * @property {boolean} [disabled]
 * @property {boolean} [visible]
 * @property {string|null} [tooltip]
 * @property {Array<string|{value: any, label?: string}>} [options]
 * @property {FormLookupSpec|null} [lookup]
 * @property {FormWidgetValidation|null} [validation]
 * @property {{horizontal?: string, vertical?: string}|null} [alignment]
 * @property {Record<string, any>} [properties]
 */

/**
 * @typedef {Object} FormSubformSpec
 * @property {string|null} [formId]
 * @property {string|null} [datasourceId]
 * @property {string|null} [tableName]
 * @property {string|null} [title]
 * @property {"TABULAR"|"SINGLE"} [displayMode]
 * @property {"LINKED_FIELDS"|"RELATIONSHIP"|"PREDICATE"} [linkMode]
 * @property {Record<string, string>} [fieldMappings]
 * @property {string|null} [parentField]
 * @property {string|null} [childField]
 * @property {string|null} [predicate]
 * @property {boolean} [readOnly]
 * @property {boolean} [allowAdd]
 * @property {boolean} [allowEdit]
 * @property {boolean} [allowDelete]
 * @property {Record<string, string>} [viewParameters]
 * @property {number|null} [maxRows]
 */

/**
 * @typedef {Object} FormCell
 * @property {number} row
 * @property {number} column
 * @property {number} [rowSpan]
 * @property {number} [colSpan]
 * @property {"EMPTY"|"WIDGET"|"SUBFORM"} contentKind
 * @property {FormWidget} [widget]
 * @property {FormSubformSpec} [subform]
 */

/**
 * @typedef {Object} FormDef
 * @property {string} id
 * @property {string} [title]
 * @property {string|null} [description]
 * @property {string|null} [datasourceId]
 * @property {string|null} [tableName]
 * @property {boolean} [readOnly]
 * @property {boolean} [allowFilter]
 * @property {boolean} [allowSort]
 * @property {Record<string, string>} [viewParameters]
 * @property {Array<Record<string, any>>} [writeTargets]
 * @property {Record<string, any>|null} [codeBehind]
 * @property {FormTrack[]} columns
 * @property {FormTrack[]} rows
 * @property {FormCell[]} cells
 * @property {Record<string, any>} [properties]
 */

/**
 * @typedef {Object} FormRuntimeState
 * @property {FormDef|null} form
 * @property {any} schema
 * @property {Array<Record<string, any>>} allRows
 * @property {Array<Record<string, any>>} rows
 * @property {any} pageInfo
 * @property {number} recordIndex
 * @property {boolean} isNewRecord
 * @property {Record<string, any>} values
 * @property {Record<string, any>} baselineValues
 * @property {boolean} isDirty
 * @property {Map<string, string>} rowEtags
 * @property {string|null} currentRowEtag
 * @property {any} staleRecordEvent
 * @property {Map<string, any[]>} remoteRowEditors
 * @property {string} _lastReportedEditingSig
 * @property {Record<string, string>} fieldErrors
 * @property {boolean} showRecordList
 * @property {Record<string, any>} subformData
 * @property {Record<string, any[]>} lookupCache
 * @property {Record<string, string>} viewParams
 * @property {number} renderSeq
 * @property {any} actionOutput
 * @property {FormRenderContext|null} activeCtx
 * @property {Record<string, any>} widgetStatePatches
 * @property {Record<string, any>} lastCommittedValues
 * @property {string} globalFilter
 * @property {Record<string, string>} colFilters
 * @property {boolean} showColFilters
 * @property {Array<{col: string, dir: "asc"|"desc"}>} sortSpecs
 */

/**
 * @typedef {Object} FormEditorState
 * @property {string|null} editingId
 * @property {"VISUAL"|"PREVIEW"|"JSON"} mode
 * @property {FormDef} draft
 * @property {number} selectedRow
 * @property {number} selectedCol
 * @property {{anchorRow: number, anchorCol: number, focusRow: number, focusCol: number}} selection
 * @property {{kind: "col"|"row", index: number}|null} activeTrack
 * @property {any} boundSchema
 * @property {any[]} boundColumns
 * @property {any} boundViewMeta
 * @property {any[]} relatedTables
 * @property {any[]} referencedTables
 * @property {any[]} allRelationships
 * @property {Record<string, any>} subformSchemas
 * @property {Record<string, any>} subformRelationshipsCache
 * @property {FormDef[]} undoStack
 * @property {FormDef[]} redoStack
 * @property {FormCell|null} clipboardCell
 * @property {boolean} inspectorOpen
 * @property {boolean} settingsOpen
 * @property {boolean} paletteOpen
 * @property {Record<string, any>|null} previewValues
 * @property {Record<string, any>} previewSubformData
 * @property {Record<string, any>|null} previewRowSample
 */

/**
 * @typedef {Object} FormRenderContext
 * @property {FormDef} form
 * @property {Record<string, any>} values
 * @property {Record<string, any>} originalValues
 * @property {any} schema
 * @property {boolean} readOnly
 * @property {boolean} allowTrackResize
 * @property {boolean} isNewRecord
 * @property {number} recordIndex
 * @property {number} recordCount
 * @property {Record<string, string>} fieldErrors
 * @property {Record<string, any>} subformData
 * @property {Record<string, any[]>} lookupCache
 * @property {number} renderSeq
 * @property {() => boolean} isStale
 * @property {Set<string>} visitedForms
 * @property {any[]} widgetBindings
 * @property {any[]} subformBindings
 * @property {(field: string, val: any) => void} onFieldChange
 * @property {(field: string, val: any, widget?: FormWidget|null) => void} [onFieldCommit]
 * @property {(actionPayload: any) => void} [onAction]
 */

/**
 * @typedef {Object} FormsControllerDeps
 * @property {Record<string, any>} els
 * @property {boolean} [appMode]
 * @property {() => boolean} [isAppReadOnly]
 * @property {(url: string, options?: any) => Promise<any>} apiJson
 * @property {(data: any, status?: any) => string} formatApiErrorMessage
 * @property {() => any} getSiteInfo
 * @property {() => {datasourceId: string, tableName: string}|null} getActiveBindableTarget
 * @property {(panelEl: HTMLElement|null) => void} openWorkspacePanel
 * @property {(panelEl: HTMLElement|null) => void} closeWorkspacePanel
 * @property {(opts?: any) => Promise<any>} loadSiteInfo
 * @property {(form: FormDef, opts?: any) => Promise<any>} openFormView
 * @property {(form: FormDef, filterText: string) => Promise<any>} openFormWithFilter
 * @property {(formId: string) => Promise<any>} openFormDatasource
 * @property {(uri: string) => Promise<any>} navigateToUri
 * @property {(type: string, msg: string) => void} showBanner
 * @property {(val: any, filterExpr: string, colType?: string) => boolean} matchesColumnFilter
 * @property {(a: any, b: any, colType?: string) => number} compareGridValues
 * @property {(val: any) => string} valueToFilterString
 * @property {(raw: string) => boolean} isSimpleServerFilterExpr
 * @property {(formId: string) => void} clearWorkspaceGridIfActiveForm
 * @property {(opts: any) => void} openTextCellModal
 * @property {(viewSummary: any, opts?: any) => void} openViewParamsModal
 * @property {(repo: string, path: string, content?: string) => Promise<any>} openGitFileEditorByPath
 * @property {() => string} getTextPopupIconSvg
 * @property {() => string} [getClientId]
 * @property {(dsId: string|null, tableName: string|null, rowKeys: string[], surface?: string) => void} [reportRowEditing]
 * @property {(dsId: string, tableName: string) => Promise<any>} [fetchTableEditingSnapshot]
 */

export {};
