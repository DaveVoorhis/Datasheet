export const OPENAI_OPENAPI_PRESET_YAML = `openapi: 3.1.0
info:
  title: OpenAI API (Starter Spec)
  version: "1.0"
servers:
  - url: https://api.openai.com/v1
paths:
  /models:
    get:
      operationId: listModels
      summary: List available OpenAI models
      tags: [Models]
      responses:
        "200":
          description: Model list
          content:
            application/json:
              schema:
                type: object
                properties:
                  object:
                    type: string
                  data:
                    type: array
                    items:
                      type: object
                      properties:
                        id:
                          type: string
                        object:
                          type: string
                        created:
                          type: integer
                        owned_by:
                          type: string
  /responses:
    post:
      operationId: createResponse
      summary: Create a model response
      tags: [Responses]
      requestBody:
        required: true
        content:
          application/json:
            example:
              model: gpt-4.1-mini
              input: "Summarize why a uniform site architecture simplifies enterprise data apps."
            schema:
              type: object
              required: [model, input]
              properties:
                model:
                  type: string
                input:
                  type: string
      responses:
        "200":
          description: Response object
  /chat/completions:
    post:
      operationId: createChatCompletion
      summary: Create a chat completion
      tags: [Chat]
      requestBody:
        required: true
        content:
          application/json:
            example:
              model: gpt-4o-mini
              messages:
                - role: user
                  content: "Hello from The Datasheet!"
            schema:
              type: object
              required: [model, messages]
              properties:
                model:
                  type: string
                messages:
                  type: array
                  items:
                    type: object
                    properties:
                      role:
                        type: string
                      content:
                        type: string
      responses:
        "200":
          description: Chat completion
  /embeddings:
    post:
      operationId: createEmbedding
      summary: Create vector embeddings for input text
      tags: [Embeddings]
      requestBody:
        required: true
        content:
          application/json:
            example:
              model: text-embedding-3-small
              input: "The Datasheet uniform site model"
            schema:
              type: object
              required: [model, input]
              properties:
                model:
                  type: string
                input:
                  type: string
      responses:
        "200":
          description: Embedding vectors
`;

export const VIRTUAL_ROW_HEIGHT = 36;

export const VIRTUAL_OVERSCAN = 12;

export const HEARTBEAT_INTERVAL_MS = 2500;

export const HEARTBEAT_TIMEOUT_MS = 2000;

export const WS_CLOSE_PROBE_DELAY_MS = 850;

export const ROW_DELETE_SVG = `<svg viewBox="0 0 12 12" width="10" height="10" aria-hidden="true"><path d="M2.5 2.5L9.5 9.5M9.5 2.5L2.5 9.5" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/></svg>`;

export const ROW_CHECK_SVG = `<svg viewBox="0 0 12 12" width="10" height="10" aria-hidden="true"><path d="M2 6.5L4.8 9.2L10 3" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" fill="none"/></svg>`;

export const TEXT_POPUP_ICON_SVG = `<svg viewBox="0 0 16 16" width="12" height="12" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M9.5 3.5H12.5V6.5"/><path d="M6.5 12.5H3.5V9.5"/><path d="M12.5 3.5L8.75 7.25"/><path d="M3.5 12.5L7.25 8.75"/></svg>`;

export const TEXT_CELL_MODAL_MIN_W = 480;

export const TEXT_CELL_MODAL_MIN_H = 360;

export const TEXT_CELL_WIDTH_STORAGE_KEY = "datasheet.textCellModal.width";

export const TEXT_CELL_HEIGHT_STORAGE_KEY = "datasheet.textCellModal.height";

export const FK_ACTION_OPTIONS = ["NO ACTION", "CASCADE", "SET NULL", "RESTRICT", "SET DEFAULT"];

export const SIDEBAR_DEFAULT_WIDTH = 290;

export const SIDEBAR_MIN_WIDTH = 200;

export const SIDEBAR_MIN_WORKSPACE_WIDTH = 360;
