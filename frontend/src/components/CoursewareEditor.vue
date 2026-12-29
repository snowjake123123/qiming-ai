<template>
  <Teleport to="body">
    <div v-if="visible" ref="editorEl" class="cw-editor" :class="{ fullscreen: isFullscreen }" @contextmenu.prevent>
      <header class="ce-bar">
        <div class="ce-head">
          <b>{{ data?.title || '课件在线编辑' }}</b>
          <span v-if="data" class="ce-chip">v{{ data.versionNo }}</span>
          <span v-if="data" class="ce-chip ghost">{{ data.versionStatus === 'REJECTED' ? '已驳回待修改' : '草稿' }}</span>
          <span v-if="data" class="ce-chip ghost">第 {{ pageNo }} / {{ total }} 页</span>
          <span class="ce-save" :class="saveStatus">{{ saveStatusText }}</span>
        </div>
        <div class="ce-actions">
          <button class="ce-btn icon" title="撤销 Ctrl+Z" :disabled="!canUndo || saving" @click="undo">↶</button>
          <button class="ce-btn icon" title="重做 Ctrl+Shift+Z" :disabled="!canRedo || saving" @click="redo">↷</button>
          <button class="ce-btn" :disabled="!data" @click="openPreview">预览</button>
          <button class="ce-btn" @click="toggleFullscreen">{{ isFullscreen ? '退出全屏' : '全屏' }}</button>
          <button class="ce-btn" :disabled="!data || aiLoading" @click="openAiPanel">{{ aiLoading ? 'AI 分析中…' : 'AI 助手' }}</button>
          <button class="ce-btn" :disabled="!data || saving" @click="saveOnly">{{ saving ? '保存中…' : '保存' }}</button>
          <button class="ce-btn primary" :disabled="!data || saving || submitting" @click="saveAndSubmit">
            {{ submitting ? '提交中…' : '保存并提交审核' }}
          </button>
          <button class="ce-btn ghost" @click="close">退出</button>
        </div>
      </header>

      <div v-if="conflict" class="ce-conflict">
        <span>{{ conflictMsg || '当前版本已被其他人修改，请刷新后再保存。' }}</span>
        <button class="ce-btn small" @click="copyLocalBackup">复制本地备份</button>
        <button class="ce-btn small primary" @click="reloadLatest">重新加载最新版本</button>
      </div>

      <div v-if="loading" class="ce-loading">正在加载可编辑课件…</div>
      <div v-else-if="data && scene" class="ce-body">
        <!-- 左侧页面 -->
        <aside class="ce-pages">
          <div class="ce-panel-head"><b>页面</b><span>{{ total }} 页</span></div>
          <div class="ce-page-list" @dragover.prevent>
            <div v-for="(p, idx) in scene.pages" :key="p.id || idx" class="ce-page-item"
                 :class="{ on: pageIndex === idx, dragging: dragPageIndex === idx }" draggable="true"
                 @click="gotoPage(idx)" @dragstart="onPageDragStart(idx, $event)" @dragover.prevent
                 @drop.prevent="onPageDrop(idx)">
              <div class="ce-thumb">
                <SceneRenderer :scene="scene" :page-index="idx" :version-id="data.versionId"
                               :play-token="data.playToken" mode="thumb" />
              </div>
              <span class="ce-page-no">{{ idx + 1 }}</span>
              <span v-if="pageQuizCount(p)" class="ce-quiz-tag">题 {{ pageQuizCount(p) }}</span>
              <span v-if="commentCount(idx + 1)" class="ce-cmt-tag">评 {{ commentCount(idx + 1) }}</span>
            </div>
          </div>
          <div class="ce-add-actions">
            <button class="ce-btn small primary" :disabled="working" @click="openTemplateModal">＋ 新增页面 / 模板</button>
            <button class="ce-btn small" :disabled="working" @click="pickAddImage">＋ 上传图片页</button>
            <input ref="addImageInput" type="file" accept="image/*" hidden @change="onAddImage" />
          </div>
        </aside>

        <!-- 中间画布 -->
        <main class="ce-center">
          <div class="ce-toolbar">
            <button class="ce-btn small" :disabled="working" @click="addTextAtCenter">＋ 文字</button>
            <div class="ce-menu-wrap">
              <button class="ce-btn small" :disabled="working" @click.stop="toggleMenu('shape')">形状 ▾</button>
              <div v-if="openMenu === 'shape'" class="ce-menu" @click.stop>
                <button v-for="s in SHAPE_OPTIONS" :key="s.key" class="ce-menu-item" @click="addShapeElement(s.key)">{{ s.name }}</button>
              </div>
            </div>
            <button class="ce-btn small" :disabled="working" @click="addLineElement">线条</button>
            <button class="ce-btn small" :disabled="working" @click="addHighlightElement">高亮</button>
            <button class="ce-btn small" :disabled="working" @click="addMaskElement">遮罩</button>
            <div class="ce-menu-wrap">
              <button class="ce-btn small" :disabled="working" @click.stop="toggleMenu('insert')">插入 ▾</button>
              <div v-if="openMenu === 'insert'" class="ce-menu" @click.stop>
                <button class="ce-menu-item" @click="pickAssetUpload('insert', null, 'image')">图片</button>
                <button class="ce-menu-item" @click="pickAssetUpload('insert', null, 'audio')">音频</button>
                <button class="ce-menu-item" @click="pickAssetUpload('insert', null, 'video')">视频</button>
                <button class="ce-menu-item" @click="addQuizElement">互动测验</button>
              </div>
            </div>
            <div class="ce-menu-wrap">
              <button class="ce-btn small" :disabled="working" @click.stop="toggleMenu('tool')">学科工具 ▾</button>
              <div v-if="openMenu === 'tool'" class="ce-menu wide" @click.stop>
                <button v-for="t in SUBJECT_TOOLS" :key="t.key" class="ce-menu-item" @click="insertSubjectTool(t.key)">
                  <b>{{ t.name }}</b><em>{{ t.desc }}</em>
                </button>
              </div>
            </div>
            <span class="ce-divider"></span>
            <button class="ce-btn small" :disabled="!primary" @click="duplicateSelected">复制</button>
            <button class="ce-btn small" :disabled="!primary" @click="copySelected">复制副本</button>
            <button class="ce-btn small" :disabled="!primary" @click="pasteClipboard">粘贴</button>
            <button class="ce-btn small danger" :disabled="!primary" @click="deleteSelected">删除</button>
            <span class="ce-divider"></span>
            <button class="ce-btn small" :disabled="!primary" title="上移一层" @click="moveLayer('up')">上移层</button>
            <button class="ce-btn small" :disabled="!primary" title="下移一层" @click="moveLayer('down')">下移层</button>
            <button class="ce-btn small" :disabled="!primary" title="置顶" @click="moveLayer('top')">置顶</button>
            <button class="ce-btn small" :disabled="!primary" title="置底" @click="moveLayer('bottom')">置底</button>
            <span class="ce-divider"></span>
            <div class="ce-menu-wrap">
              <button class="ce-btn small" :disabled="!primary" @click.stop="toggleMenu('align')">对齐 ▾</button>
              <div v-if="openMenu === 'align'" class="ce-menu" @click.stop>
                <button class="ce-menu-item" @click="alignSelected('left')">左对齐</button>
                <button class="ce-menu-item" @click="alignSelected('hcenter')">水平居中</button>
                <button class="ce-menu-item" @click="alignSelected('right')">右对齐</button>
                <button class="ce-menu-item" @click="alignSelected('top')">顶部对齐</button>
                <button class="ce-menu-item" @click="alignSelected('vcenter')">垂直居中</button>
                <button class="ce-menu-item" @click="alignSelected('bottom')">底部对齐</button>
                <button class="ce-menu-item" :disabled="selectedIds.length < 3" @click="distribute('h')">水平等距</button>
                <button class="ce-menu-item" :disabled="selectedIds.length < 3" @click="distribute('v')">垂直等距</button>
              </div>
            </div>
            <button class="ce-btn small" :disabled="!primary" @click="toggleLockSelected">{{ primary?.locked ? '解锁' : '锁定' }}</button>
          </div>

          <div ref="stageEl" class="ce-stage" @pointerdown.self="clearSelection">
            <div v-if="!page" class="ce-empty">暂无页面</div>
            <div v-else ref="pageFrame" class="ce-page-frame" :style="frameStyle" @pointerdown="onFrameDown" @dblclick="onFrameDblClick">
              <SceneRenderer :scene="scene" :page-index="pageIndex" :version-id="data.versionId"
                             :play-token="data.playToken" mode="edit" />
              <div class="ce-sel-layer">
                <div v-for="el in selectedElements" :key="el.id" class="ce-sel-box" :class="{ locked: el.locked }"
                     :style="selBoxStyle(el)" @pointerdown.stop="startMove($event, el)">
                  <span v-if="selectedIds.length > 1" class="ce-sel-tag">{{ el.name || typeName(el.type) }}</span>
                  <template v-if="el.id === primaryId && !el.locked">
                    <div v-for="h in HANDLES" :key="h" class="ce-handle" :class="'h-' + h"
                         @pointerdown.stop="startResize($event, el, h)"></div>
                    <div class="ce-rotate-stem"></div>
                    <div class="ce-rotate-handle" title="拖动旋转，按住 Shift 每 15° 吸附" @pointerdown.stop="startRotate($event, el)"></div>
                  </template>
                </div>
                <div v-if="marquee" class="ce-marquee" :style="marqueeStyle"></div>
                <div v-for="(g, gi) in guides" :key="gi" class="ce-guide" :class="g.axis" :style="guideStyle(g)"></div>
              </div>
            </div>
          </div>
          <div class="ce-tip">
            拖拽移动、拖控制点缩放、拖上方圆点旋转；Shift 多选 / 框选；Ctrl+Z 撤销，Ctrl+S 保存，方向键微调；Delete 删除。所有修改只写入当前个人派生版本，基线不受影响。
          </div>
        </main>

        <!-- 右侧面板 -->
        <aside class="ce-right">
          <div class="ce-tabs">
            <button v-for="t in SIDE_TABS" :key="t.key" :class="{ on: sideTab === t.key }" @click="switchTab(t.key)">{{ t.label }}</button>
          </div>

          <!-- 属性 -->
          <div v-if="sideTab === 'props'" class="ce-panel-body">
            <template v-if="primary">
              <div class="ce-prop-head">
                <b>{{ primary.name || typeName(primary.type) }}</b>
                <span class="ce-type-chip">{{ typeName(primary.type) }}</span>
              </div>

              <template v-if="primary.type === 'text'">
                <label class="ce-label">文字内容</label>
                <textarea id="ce-prop-text" v-model="primary.text" class="ce-input" rows="3" maxlength="2000"
                          @focus="beginEdit" @input="markFieldDirty"></textarea>
                <label class="ce-label">字号 <em>{{ Number(primary.fontSize || 3.2).toFixed(1) }} cqw</em></label>
                <input v-model.number="primary.fontSize" type="range" min="1" max="12" step="0.1" @pointerdown="pushHistory" @input="markDirty" />
                <div class="ce-grid2">
                  <div><label class="ce-label">文字颜色</label><input v-model="primary.color" type="color" class="ce-color" @focus="beginEdit" @input="markFieldDirty" /></div>
                  <div><label class="ce-label">底色</label>
                    <div class="row gap-sm">
                      <input v-model="primary.bg" type="color" class="ce-color" @focus="beginEdit" @input="markFieldDirty" />
                      <button class="ce-btn small" @click="pushHistory(); primary.bg = ''; markDirty()">透明</button>
                    </div>
                  </div>
                </div>
                <div class="row gap-sm wrap">
                  <button class="ce-btn small" :class="{ on: primary.bold }" @click="pushHistory(); primary.bold = !primary.bold; markDirty()">加粗</button>
                  <button class="ce-btn small" :class="{ on: primary.italic }" @click="pushHistory(); primary.italic = !primary.italic; markDirty()">斜体</button>
                  <button class="ce-btn small" :class="{ on: primary.underline }" @click="pushHistory(); primary.underline = !primary.underline; markDirty()">下划线</button>
                  <button class="ce-btn small" :class="{ on: primary.shadow }" @click="pushHistory(); primary.shadow = !primary.shadow; markDirty()">阴影</button>
                </div>
                <label class="ce-label">水平对齐</label>
                <div class="ce-seg">
                  <button v-for="a in ['left','center','right']" :key="a" :class="{ on: primary.align === a }" @click="pushHistory(); primary.align = a; markDirty()">{{ { left: '左', center: '中', right: '右' }[a] }}</button>
                </div>
                <label class="ce-label">垂直对齐</label>
                <div class="ce-seg">
                  <button v-for="a in ['top','middle','bottom']" :key="a" :class="{ on: primary.valign === a }" @click="pushHistory(); primary.valign = a; markDirty()">{{ { top: '上', middle: '中', bottom: '下' }[a] }}</button>
                </div>
                <label class="ce-label">行距 <em>{{ Number(primary.lineHeight || 1.35).toFixed(2) }}</em></label>
                <input v-model.number="primary.lineHeight" type="range" min="0.9" max="2.6" step="0.05" @pointerdown="pushHistory" @input="markDirty" />
                <label class="ce-label">样式预设</label>
                <div class="ce-presets">
                  <button v-for="preset in OVERLAY_PRESETS" :key="preset.name" type="button" class="ce-preset"
                          :class="{ on: primary.color === preset.color && (primary.bg || '') === preset.bg }"
                          @click="applyTextPreset(preset)">
                    <span :style="{ background: preset.bg || 'transparent', color: preset.color, border: preset.bg ? 'none' : '1px solid ' + preset.color }">文</span>
                    {{ preset.name }}
                  </button>
                </div>
              </template>

              <template v-else-if="primary.type === 'shape'">
                <label class="ce-label">形状</label>
                <select v-model="primary.shape" class="ce-input" @focus="beginEdit" @change="markFieldDirty">
                  <option v-for="s in SHAPE_OPTIONS" :key="s.key" :value="s.key">{{ s.name }}</option>
                </select>
                <div class="ce-grid2">
                  <div><label class="ce-label">填充色</label>
                    <div class="row gap-sm"><input v-model="primary.fill" type="color" class="ce-color" @focus="beginEdit" @input="markFieldDirty" /><button class="ce-btn small" @click="pushHistory(); primary.fill = ''; markDirty()">无</button></div>
                  </div>
                  <div><label class="ce-label">边框色</label>
                    <div class="row gap-sm"><input v-model="primary.stroke" type="color" class="ce-color" @focus="beginEdit" @input="markFieldDirty" /><button class="ce-btn small" @click="pushHistory(); primary.stroke = ''; primary.strokeWidth = 0; markDirty()">无</button></div>
                  </div>
                </div>
                <label class="ce-label">边框粗细 <em>{{ Number(primary.strokeWidth || 0).toFixed(1) }}</em></label>
                <input v-model.number="primary.strokeWidth" type="range" min="0" max="16" step="0.5" @pointerdown="pushHistory" @input="markDirty" />
              </template>

              <template v-else-if="primary.type === 'line'">
                <label class="ce-label">线条颜色</label>
                <input v-model="primary.stroke" type="color" class="ce-color" @focus="beginEdit" @input="markFieldDirty" />
                <label class="ce-label">粗细 <em>{{ Number(primary.strokeWidth || 2).toFixed(1) }}</em></label>
                <input v-model.number="primary.strokeWidth" type="range" min="0.5" max="20" step="0.5" @pointerdown="pushHistory" @input="markDirty" />
              </template>

              <template v-else-if="primary.type === 'highlight' || primary.type === 'mask'">
                <label class="ce-label">颜色</label>
                <input v-model="primary.fill" type="color" class="ce-color" @focus="beginEdit" @input="markFieldDirty" />
                <label class="ce-label">不透明度 <em>{{ Math.round((primary.opacity ?? 1) * 100) }}%</em></label>
                <input v-model.number="primary.opacity" type="range" min="0.1" max="1" step="0.05" @pointerdown="pushHistory" @input="markDirty" />
              </template>

              <template v-else-if="primary.type === 'image'">
                <div class="ce-img-preview">
                  <img v-if="elementSrc(primary)" :src="elementSrc(primary)" alt="" />
                  <span v-else>未选择图片素材</span>
                </div>
                <button class="ce-btn small" @click="pickAssetUpload('replace', primary.id, 'image')">上传并替换图片</button>
                <label class="ce-label">填充方式</label>
                <div class="ce-seg">
                  <button v-for="f in ['contain','cover','fill']" :key="f" :class="{ on: primary.fit === f }" @click="pushHistory(); primary.fit = f; markDirty()">{{ { contain: '完整', cover: '裁切', fill: '拉伸' }[f] }}</button>
                </div>
              </template>

              <template v-else-if="primary.type === 'audio' || primary.type === 'video'">
                <label class="ce-label">显示名称</label>
                <input v-model="primary.label" class="ce-input" maxlength="120" placeholder="例如：Unit 3 课文录音" @focus="beginEdit" @input="markFieldDirty" />
                <button class="ce-btn small" @click="pickAssetUpload('replace', primary.id, primary.type)">上传并替换{{ primary.type === 'audio' ? '音频' : '视频' }}</button>
                <div class="small muted" style="line-height:1.6">授课时学生可在页面上直接播放；编辑态显示占位块。</div>
              </template>

              <template v-else-if="primary.type === 'quiz'">
                <label class="ce-label">题干</label>
                <textarea v-model="primary.question" class="ce-input" rows="2" maxlength="500" @focus="beginEdit" @input="markFieldDirty"></textarea>
                <label class="ce-label">选项（最多 6 个）</label>
                <div v-for="(opt, idx) in primary.options" :key="idx" class="ce-quiz-opt-row">
                  <button class="ce-opt-radio" :class="{ on: primary.answer === idx }" :title="'设为正确答案'" @click="pushHistory(); primary.answer = idx; markDirty()">{{ letterOf(idx) }}</button>
                  <input v-model="primary.options[idx]" class="ce-input" maxlength="160" @focus="beginEdit" @input="markFieldDirty" />
                  <button class="ce-btn small danger" :disabled="primary.options.length <= 2" @click="removeQuizOption(primary, idx)">×</button>
                </div>
                <button class="ce-btn small" :disabled="primary.options.length >= 6" @click="addQuizOption(primary)">＋ 添加选项</button>
                <label class="ce-label">答案解析</label>
                <textarea v-model="primary.explain" class="ce-input" rows="2" maxlength="500" @focus="beginEdit" @input="markFieldDirty"></textarea>
                <div class="small muted">正确答案：{{ letterOf(primary.answer) }}（点击选项前的字母可切换）</div>
              </template>

              <div class="ce-section-title">位置与尺寸</div>
              <div class="ce-grid4">
                <label class="ce-mini">X<input v-model.number="primary.x" type="number" step="0.5" @focus="beginEdit" @change="markFieldDirty" /></label>
                <label class="ce-mini">Y<input v-model.number="primary.y" type="number" step="0.5" @focus="beginEdit" @change="markFieldDirty" /></label>
                <label class="ce-mini">宽<input v-model.number="primary.w" type="number" step="0.5" @focus="beginEdit" @change="markFieldDirty" /></label>
                <label class="ce-mini">高<input v-model.number="primary.h" type="number" step="0.5" @focus="beginEdit" @change="markFieldDirty" /></label>
              </div>
              <label class="ce-label">旋转 <em>{{ Number(primary.rotate || 0).toFixed(0) }}°</em></label>
              <input v-model.number="primary.rotate" type="range" min="-180" max="180" step="1" @pointerdown="pushHistory" @input="markDirty" />
              <label class="ce-label">不透明度 <em>{{ Math.round((primary.opacity ?? 1) * 100) }}%</em></label>
              <input v-model.number="primary.opacity" type="range" min="0.05" max="1" step="0.05" @pointerdown="pushHistory" @input="markDirty" />
              <div class="row gap-sm wrap" style="margin-top: 8px">
                <button class="ce-btn small" @click="duplicateSelected">创建副本</button>
                <button class="ce-btn small" @click="toggleLockSelected">{{ primary.locked ? '解锁' : '锁定' }}</button>
                <button class="ce-btn small danger" @click="deleteSelected">删除元素</button>
              </div>
            </template>
            <template v-else>
              <div class="ce-empty-side">
                <p>未选中元素。点击画布中的元素即可编辑，或从左侧新增页面、从上方工具栏插入内容。</p>
                <div class="ce-section-title" style="margin-top: 4px">当前页背景</div>
                <label class="ce-label">背景类型</label>
                <div class="ce-seg">
                  <button :class="{ on: page.background.type === 'color' }" @click="setPageBg('color')">纯色</button>
                  <button :class="{ on: page.background.type === 'gradient' }" @click="setPageBg('gradient')">渐变</button>
                  <button :class="{ on: page.background.type === 'image' }" @click="setPageBg('image')">原页图</button>
                </div>
                <div v-if="page.background.type !== 'image'" class="ce-grid2">
                  <div><label class="ce-label">主色</label><input v-model="page.background.color" type="color" class="ce-color" @focus="beginEdit" @input="markFieldDirty" /></div>
                  <div v-if="page.background.type === 'gradient'"><label class="ce-label">辅色</label><input v-model="page.background.color2" type="color" class="ce-color" @focus="beginEdit" @input="markFieldDirty" /></div>
                </div>
                <div class="small muted" style="line-height:1.6">“原页图”使用上传时转换的栅格页作为背景；纯色 / 渐变背景适合全新排版页。</div>
              </div>
            </template>
          </div>

          <!-- 图层 -->
          <div v-else-if="sideTab === 'layers'" class="ce-panel-body">
            <div class="ce-panel-tip">上层显示在最前面。点击选择，Shift 可多选；可切换显示 / 锁定。</div>
            <div v-if="!layers.length" class="ce-empty-side">当前页还没有元素，先从上方工具栏插入文字、形状或图片。</div>
            <div v-for="el in layers" :key="el.id" class="ce-layer-item" :class="{ on: selectedIds.includes(el.id) }"
                 @click="selectLayer(el, $event)">
              <span class="ce-layer-type">{{ typeIcon(el.type) }}</span>
              <span class="ce-layer-name">{{ el.name || typeName(el.type) }}<em v-if="el.text"> · {{ shortText(el.text) }}</em></span>
              <button class="ce-layer-btn" :title="el.visible === false ? '显示' : '隐藏'" @click.stop="pushHistory(); el.visible = el.visible === false; markDirty()">{{ el.visible === false ? '隐' : '显' }}</button>
              <button class="ce-layer-btn" :title="el.locked ? '解锁' : '锁定'" @click.stop="pushHistory(); el.locked = !el.locked; markDirty()">{{ el.locked ? '锁' : '开' }}</button>
              <button class="ce-layer-btn" title="上移一层" @click.stop="selectOnly(el.id); moveLayer('up')">↑</button>
              <button class="ce-layer-btn" title="下移一层" @click.stop="selectOnly(el.id); moveLayer('down')">↓</button>
            </div>
          </div>

          <!-- 页面 / 主题 -->
          <div v-else-if="sideTab === 'page'" class="ce-panel-body">
            <div class="ce-section-title">主题风格</div>
            <div class="ce-theme-grid">
              <button v-for="t in THEMES" :key="t.key" class="ce-theme-card" :class="{ on: scene.theme === t.key }" @click="applyTheme(t.key)">
                <span class="ce-theme-swatch" :style="{ background: `linear-gradient(135deg, ${t.bg[0]}, ${t.bg[1]})` }"><i :style="{ background: t.accent }"></i></span>
                <span>{{ t.name }}</span>
              </button>
            </div>
            <div class="small muted" style="line-height:1.6">切换主题会更新原生页（纯色 / 渐变背景）的配色；原页图背景保持不变。</div>
            <button class="ce-btn small" @click="openTemplateModal">＋ 从模板新增页面</button>
            <div class="ce-section-title">当前页</div>
            <div class="small muted" style="line-height:1.7">版式：{{ page.layout || 'image' }} · 元素 {{ page.elements.length }} 个 · 第 {{ pageNo }} 页</div>
            <div class="row gap-sm wrap">
              <button class="ce-btn small" :disabled="working || pageIndex <= 0" @click="movePageBy(-1)">上移一页</button>
              <button class="ce-btn small" :disabled="working || pageIndex >= total - 1" @click="movePageBy(1)">下移一页</button>
              <button class="ce-btn small" :disabled="working" @click="duplicatePage">复制本页</button>
              <button class="ce-btn small" :disabled="working" @click="pickReplaceImage">替换为图片页</button>
              <input ref="replaceImageInput" type="file" accept="image/*" hidden @change="onReplaceImage" />
              <button class="ce-btn small danger" :disabled="working || total <= 1" @click="deletePage">删除本页</button>
            </div>
            <div class="small muted">提示：拖拽左侧页面缩略图可调整页序；复制本页会连同元素与备注一起复制。</div>
          </div>

          <!-- 素材库 -->
          <div v-else-if="sideTab === 'assets'" class="ce-panel-body">
            <div class="row gap-sm" style="align-items:center">
              <button class="ce-btn small primary" @click="pickAssetUpload('insert', null, '')">上传素材</button>
              <select v-model="assetFilter" class="ce-input" style="width: 96px">
                <option value="">全部</option>
                <option value="image">图片</option>
                <option value="audio">音频</option>
                <option value="video">视频</option>
              </select>
              <button class="ce-btn small" @click="loadAssets">刷新</button>
            </div>
            <div class="small muted" style="line-height:1.6">点击素材即可插入当前页：图片作为图片元素，音视频作为可播放元素。单个素材上限：图片 15MB、音频 40MB、视频 200MB。</div>
            <div v-if="!filteredAssets.length" class="ce-empty-side">还没有素材，点上方「上传素材」添加图片、音频或视频。</div>
            <div class="ce-asset-grid">
              <div v-for="a in filteredAssets" :key="a.id" class="ce-asset-item" @click="insertAsset(a)">
                <div class="ce-asset-thumb">
                  <img v-if="a.type === 'image'" :src="api.coursewareAssetUrl(a.id)" alt="" />
                  <span v-else>{{ a.type === 'audio' ? '♪' : '▶' }}</span>
                </div>
                <div class="ce-asset-name" :title="a.name">{{ a.name }}</div>
                <button class="ce-asset-del" title="删除素材" @click.stop="removeAsset(a)">×</button>
              </div>
            </div>
          </div>

          <!-- 评论 -->
          <div v-else-if="sideTab === 'comments'" class="ce-panel-body">
            <div class="row gap-sm" style="align-items:center">
              <label class="ce-check"><input v-model="commentFilterCurrent" type="checkbox" /> 只看当前页</label>
              <span class="ce-spacer"></span>
              <span class="small muted">共 {{ comments.length }} 条</span>
              <button class="ce-btn small" @click="loadComments(true)">刷新</button>
            </div>
            <div class="ce-comment-box">
              <textarea v-model="commentText" class="ce-input" rows="3" maxlength="1000" placeholder="写下修改建议，可用 @ 提醒同事，例如：@教研王老师 第 3 页节奏建议压缩"></textarea>
              <div v-if="selectedMentions.length" class="ce-mention-chips">
                <span v-for="u in selectedMentions" :key="u.id" class="ce-mention-chip">@{{ u.name }}<button @click="removeMention(u)">×</button></span>
              </div>
              <div class="row gap-sm" style="align-items:center; position: relative">
                <button class="ce-btn small" @click="toggleMentionPicker">@ 提及</button>
                <span class="ce-spacer"></span>
                <button class="ce-btn small primary" :disabled="commentSubmitting || !commentText.trim()" @click="submitComment">{{ commentSubmitting ? '发送中…' : '发表评论' }}</button>
                <div v-if="mentionOpen" class="ce-mention-pop">
                  <div class="small muted" style="padding: 4px 8px">选择要 @ 的同事</div>
                  <div v-if="!mentionUsers.length" class="small muted" style="padding: 8px">暂无可提及成员</div>
                  <button v-for="u in mentionUsers" :key="u.id" class="ce-mention-item" @click="pickMention(u)">
                    <b>{{ u.name }}</b><span>{{ u.title || roleName(u.role) }}</span>
                  </button>
                </div>
              </div>
            </div>
            <div v-if="!filteredComments.length" class="ce-empty-side">还没有评论，写下第一条修改建议吧。</div>
            <div v-for="c in filteredComments" :key="c.id" class="ce-comment-item" :class="{ resolved: c.resolved }">
              <div class="ce-comment-head">
                <b>{{ c.userName }}</b>
                <span class="ce-comment-page" @click="gotoPage((c.pageNo || 1) - 1)">第 {{ c.pageNo }} 页</span>
                <span class="small muted">{{ formatTime(c.createdAt) }}</span>
                <span v-if="c.resolved" class="ce-resolved-tag">已解决</span>
              </div>
              <div class="ce-comment-content">{{ c.content }}</div>
              <div v-if="c.mentionUsers?.length" class="ce-comment-mentions">
                <span v-for="m in c.mentionUsers" :key="m.id">@{{ m.name }}</span>
              </div>
              <div class="row gap-sm">
                <button class="ce-btn small" @click="toggleCommentResolved(c)">{{ c.resolved ? '重新打开' : '标记解决' }}</button>
                <button v-if="c.canDelete" class="ce-btn small danger" @click="removeComment(c)">删除</button>
              </div>
            </div>
          </div>

          <!-- AI -->
          <div v-else-if="sideTab === 'ai'" class="ce-panel-body">
            <div class="ce-ai-block">
              <b class="ce-ai-title">结构化生成</b>
              <div class="ce-ai-tip">按当前页主题生成新页面、互动练习或讲授备注；未配置模型时自动使用教研模板兜底。</div>
              <div class="ce-grid2">
                <select v-model="aiGen.kind" class="ce-input">
                  <option value="page">知识点新页</option>
                  <option value="exercise">互动练习页</option>
                  <option value="notes">本页讲授备注</option>
                </select>
                <select v-model="aiGen.difficulty" class="ce-input" :disabled="aiGen.kind === 'notes'">
                  <option>基础</option><option>进阶</option><option>挑战</option>
                </select>
              </div>
              <input v-model="aiGen.topic" class="ce-input" maxlength="80" :placeholder="aiGen.kind === 'notes' ? '可选：本页主题关键词' : '输入主题，例如：一般现在时第三人称单数'" />
              <button class="ce-btn primary small" :disabled="aiGen.loading" @click="runAiGenerate">
                {{ aiGen.loading ? 'AI 生成中…' : (aiGen.kind === 'exercise' ? '生成互动练习页' : (aiGen.kind === 'notes' ? '生成本页备注' : '生成知识点新页')) }}
              </button>
              <span v-if="aiGen.source" class="ce-source">{{ aiGen.source === 'MODEL' ? '模型生成' : '教研模板' }}</span>
            </div>

            <div class="ce-ai-block">
              <b class="ce-ai-title">一键美化</b>
              <div class="ce-ai-tip">统一原生页的配色、标题层级与装饰色，让页面风格更统一。</div>
              <div class="row gap-sm">
                <button class="ce-btn primary small" :disabled="beautifyLoading" @click="runBeautify('')">{{ beautifyLoading ? '美化中…' : '一键美化当前课件' }}</button>
                <button class="ce-btn small" :disabled="beautifyLoading" @click="runBeautify('forest')">森林绿</button>
                <button class="ce-btn small" :disabled="beautifyLoading" @click="runBeautify('ocean')">海洋蓝</button>
                <button class="ce-btn small" :disabled="beautifyLoading" @click="runBeautify('ink')">书墨红</button>
              </div>
            </div>

            <div class="ce-ai-block">
              <b class="ce-ai-title">AI 改版建议</b>
              <div class="row gap-sm" style="align-items:center">
                <button class="ce-btn primary small" :disabled="aiLoading" @click="runAiSuggest">{{ aiLoading ? 'AI 分析中…' : '生成 3 个改版方案' }}</button>
                <span v-if="aiSource" class="ce-source">{{ aiSource === 'MODEL' ? '模型生成' : '基础建议' }}</span>
              </div>
              <div class="ce-ai-tip">基于当前课件页面文本、讲授备注与教材常规教学法生成；采纳后只改当前个人派生版，基线需审核通过才能升级。</div>
              <div v-if="aiLoading" class="ce-loading-inline"><span class="dot-pulse"></span>正在分析课件并生成改版方案…</div>
              <template v-else-if="aiResult">
                <p class="ce-ai-summary">{{ aiResult.summary }}</p>
                <div v-for="(sug, idx) in aiResult.suggestions" :key="sug.id || idx" class="ce-ai-card">
                  <div class="ce-ai-card-head"><b>{{ sug.title }}</b><span class="ce-ai-focus">{{ sug.focus }}</span></div>
                  <p class="ce-ai-reason">{{ sug.reason }}</p>
                  <ul class="ce-ai-items"><li v-for="(it, i) in (sug.items || [])" :key="i">{{ it }}</li></ul>
                  <div v-if="sug.basis && sug.basis.length" class="ce-ai-basis">
                    <b>引用依据</b><span v-for="(b, i) in sug.basis" :key="i">{{ b }}</span>
                  </div>
                  <div class="ce-ai-changes">
                    <div v-for="(ch, i) in (sug.changes || [])" :key="i" class="ce-ai-change">
                      <span class="ce-ai-type">{{ changeTypeText(ch.type) }}</span><span>{{ changeSummary(ch) }}</span>
                    </div>
                  </div>
                  <button type="button" class="ce-btn primary small" :disabled="applyingSug !== null" @click="applySuggestion(sug, idx)">
                    {{ applyingSug === (sug.id || idx) ? '应用中…' : '采纳此方案到当前版本' }}
                  </button>
                </div>
              </template>
              <div v-else-if="!aiLoading" class="small muted">点上方按钮，从教学节奏、课堂互动、分层练习等角度获取 3 个改版方案。</div>
            </div>
          </div>

          <!-- 备注 / 对比 / 导出 -->
          <div v-else-if="sideTab === 'note'" class="ce-panel-body">
            <label class="ce-label">第 {{ pageNo }} 页 · 讲授备注（只在老师端显示）</label>
            <textarea v-model="noteDraft" class="ce-input" rows="6" placeholder="写下这一页的讲解话术、节奏提醒，提交审核后教研会看到" @focus="beginEdit" @input="markFieldDirty"></textarea>
            <label class="ce-label" style="margin-top: 8px">改版说明（提交审核时展示给校长）</label>
            <textarea v-model="summaryDraft" class="ce-input" rows="3" maxlength="2000" placeholder="这次改了什么？例如：补充课堂互动页、调整第 3 页讲解节奏" @focus="beginEdit" @input="markFieldDirty"></textarea>
            <div class="ce-meta-line">
              <span v-if="data.subject">学科：{{ data.subject }}</span>
              <span v-if="data.stage">阶段：{{ data.stage }}</span>
              <span>共 {{ total }} 页 · 修订号 r{{ data.revision ?? 0 }}</span>
            </div>

            <div class="ce-section-title">与基线对比</div>
            <button class="ce-btn small" :disabled="diffLoading" @click="loadDiff">{{ diffLoading ? '对比中…' : (diffData ? '刷新对比' : '加载与基线对比') }}</button>
            <template v-if="diffData">
              <div class="ce-diff-summary">
                基线 v{{ diffData.baseVersionNo || '-' }}（{{ diffData.summary.basePages }} 页）→ 当前 v{{ diffData.versionNo }}（{{ diffData.summary.minePages }} 页）：
                修改 {{ diffData.summary.changedPages }} 页，新增 {{ diffData.summary.addedPages }} 页，删除 {{ diffData.summary.removedPages }} 页，共 {{ diffData.summary.totalChanges }} 处变化
              </div>
              <div v-if="diffData.mineSummary" class="small muted">改版说明：{{ diffData.mineSummary }}</div>
              <div v-for="p in diffPages" :key="p.pageNo" class="ce-diff-row" @click="gotoPage(p.pageNo - 1)">
                <b>第 {{ p.pageNo }} 页</b>
                <span class="ce-diff-tag" :class="p.status">{{ { added: '新增', removed: '删除', changed: '修改', same: '未变' }[p.status] }}</span>
                <span v-for="(c, i) in p.changes.slice(0, 4)" :key="i" class="ce-diff-change">{{ c }}</span>
              </div>
            </template>

            <div class="ce-section-title">导出</div>
            <div class="row gap-sm wrap">
              <button class="ce-btn small" :disabled="exporting" @click="doExport('pdf')">{{ exporting === 'pdf' ? '导出中…' : '导出 PDF' }}</button>
              <button class="ce-btn small" :disabled="exporting" @click="doExport('images')">{{ exporting === 'images' ? '导出中…' : '导出图片包' }}</button>
              <button class="ce-btn small" :disabled="exporting" @click="doExport('pptx')">{{ exporting === 'pptx' ? '导出中…' : '导出 PPTX' }}</button>
            </div>
            <div class="small muted" style="line-height:1.6">导出会先保存当前修改，生成带版式的 PDF / 逐页图片压缩包 / 可继续编辑的 PPTX。</div>
          </div>
        </aside>
      </div>

      <!-- 模板弹窗 -->
      <div v-if="templateOpen" class="ce-modal-mask" @click.self="templateOpen = false">
        <div class="ce-modal wide">
          <div class="ce-modal-head">
            <b>新增页面 · 选择模板</b>
            <span class="small muted">插入到第 {{ pageNo }} 页之后（当前第 {{ pageNo }} 页）</span>
            <span class="ce-spacer"></span>
            <button class="ce-btn small ghost" @click="templateOpen = false">关闭</button>
          </div>
          <div class="ce-theme-row">
            <span class="small muted">主题：</span>
            <button v-for="t in THEMES" :key="t.key" class="ce-theme-pill" :class="{ on: templateTheme === t.key }" @click="templateTheme = t.key">
              <i :style="{ background: t.accent }"></i>{{ t.name }}
            </button>
          </div>
          <div class="ce-tpl-grid">
            <button v-for="tpl in templatePreviews" :key="tpl.key" class="ce-tpl-card" @click="createFromTemplate(tpl)">
              <div class="ce-tpl-preview">
                <SceneRenderer :scene="tpl.scene" :page-index="0" mode="thumb" />
              </div>
              <b>{{ tpl.name }}</b>
              <span>{{ tpl.desc }}</span>
            </button>
          </div>
        </div>
      </div>

      <!-- 预览 -->
      <div v-if="previewOpen" class="ce-preview" @click.self="previewOpen = false">
        <div class="ce-preview-bar">
          <b>{{ data?.title }} · 预览</b>
          <span class="ce-chip ghost">第 {{ previewIndex + 1 }} / {{ total }} 页</span>
          <span class="ce-spacer"></span>
          <button class="ce-btn small" :disabled="previewIndex <= 0" @click="previewIndex--">上一页</button>
          <button class="ce-btn small" :disabled="previewIndex >= total - 1" @click="previewIndex++">下一页</button>
          <button class="ce-btn small primary" @click="previewOpen = false">退出预览</button>
        </div>
        <div class="ce-preview-stage">
          <div class="ce-preview-frame" :style="previewFrameStyle">
            <SceneRenderer :scene="scene" :page-index="previewIndex" :version-id="data.versionId"
                           :play-token="data.playToken" mode="play" interactive self-answer />
          </div>
        </div>
        <div class="ce-preview-tip">预览可点击测验选项查看反馈；音视频可播放。预览不会记录授课日志。</div>
      </div>

      <input ref="assetUploadInput" type="file" :accept="assetAccept" hidden @change="onAssetFile" />
      <Toast :text="toast" />
    </div>
  </Teleport>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { api } from '../api'
import Toast from './Toast.vue'
import SceneRenderer from './SceneRenderer.vue'
import {
  THEMES, THEME_MAP, themeOf, SHAPE_OPTIONS, OVERLAY_PRESETS, TEMPLATES, SUBJECT_TOOLS,
  ELEMENT_TYPE_NAME, baseElement, newText, newShape, newLine, newHighlight, newMask, newImage, newMedia, newQuiz,
  buildTemplatePage, buildSubjectTool, resolveElementSrc, clone, clamp, round1, uid,
  plainPageTitle, pageBullets, normalizeScene
} from '../courseware/scene'

const props = defineProps({
  visible: { type: Boolean, default: false },
  versionId: { type: [Number, String], default: null }
})
const emit = defineEmits(['close', 'saved'])

const SIDE_TABS = [
  { key: 'props', label: '属性' }, { key: 'layers', label: '图层' }, { key: 'page', label: '页面' },
  { key: 'assets', label: '素材' }, { key: 'comments', label: '评论' }, { key: 'ai', label: 'AI' }, { key: 'note', label: '备注' }
]
const HANDLES = ['nw', 'n', 'ne', 'e', 'se', 's', 'sw', 'w']
const RESIZE_HANDLES = HANDLES

const toast = ref('')
const editorEl = ref(null)
const loading = ref(false)
const working = ref(false)
const saving = ref(false)
const submitting = ref(false)
const exporting = ref('')
const dirty = ref(false)
const conflict = ref(false)
const conflictMsg = ref('')
const data = ref(null)
const scene = ref(null)
const pageIndex = ref(0)
const sideTab = ref('props')
const notes = reactive({})
const summaryDraft = ref('')
const selectedIds = ref([])
const primaryId = ref(null)
const openMenu = ref(null)
const saveStatus = ref('idle')
const lastSavedAt = ref('')
const isFullscreen = ref(false)

const stageEl = ref(null)
const pageFrame = ref(null)
const stageSize = reactive({ w: 0, h: 0 })
let stageObserver = null

const addImageInput = ref(null)
const replaceImageInput = ref(null)
const assetUploadInput = ref(null)
const assetUploadMode = ref('insert')
const assetUploadTarget = ref(null)
const assetUploadType = ref('')

const undoStack = ref([])
const redoStack = ref([])
const clipboard = ref([])
let autosaveTimer = null

const dragPageIndex = ref(-1)
const marquee = ref(null)
const guides = ref([])

// 模板
const templateOpen = ref(false)
const templateTheme = ref('classroom')

// 预览
const previewOpen = ref(false)
const previewIndex = ref(0)

// 素材
const assets = ref([])
const assetFilter = ref('')

// 评论
const comments = ref([])
const commentFilterCurrent = ref(true)
const commentText = ref('')
const commentSubmitting = ref(false)
const mentionUsers = ref([])
const selectedMentions = ref([])
const mentionOpen = ref(false)

// AI
const aiLoading = ref(false)
const aiResult = ref(null)
const aiSource = ref('')
const applyingSug = ref(null)
const aiGen = reactive({ kind: 'page', topic: '', difficulty: '基础', loading: false, source: '' })
const beautifyLoading = ref(false)

// 版本对比
const diffData = ref(null)
const diffLoading = ref(false)

const notify = (text) => {
  toast.value = text
  setTimeout(() => { if (toast.value === text) toast.value = '' }, 2600)
}

const total = computed(() => scene.value?.pages?.length || 0)
const pageNo = computed(() => pageIndex.value + 1)
const page = computed(() => scene.value?.pages?.[pageIndex.value] || null)
const primary = computed(() => {
  if (!page.value) return null
  return page.value.elements.find((el) => el.id === primaryId.value) || null
})
const selectedElements = computed(() => {
  if (!page.value) return []
  const map = new Map(page.value.elements.map((el) => [el.id, el]))
  return selectedIds.value.map((id) => map.get(id)).filter(Boolean)
})
const layers = computed(() => {
  if (!page.value) return []
  return [...page.value.elements].sort((a, b) => (b.z || 0) - (a.z || 0))
})
const canUndo = computed(() => undoStack.value.length > 0)
const canRedo = computed(() => redoStack.value.length > 0)
const saveStatusText = computed(() => {
  if (conflict.value) return '保存冲突，请刷新'
  if (saving.value) return '保存中…'
  if (saveStatus.value === 'saved') return `已保存 ${lastSavedAt.value}`
  if (dirty.value) return '有未保存修改（自动保存中）'
  return '已同步'
})
const pageFrameStyle = computed(() => frameStyle.value)
const frameStyle = computed(() => {
  const sw = stageSize.w || 800
  const sh = stageSize.h || 450
  const ratio = (scene.value?.width || 1280) / (scene.value?.height || 720)
  const maxW = Math.max(160, sw - 28)
  const maxH = Math.max(100, sh - 28)
  let w = maxW
  let h = w / ratio
  if (h > maxH) { h = maxH; w = h * ratio }
  return { width: `${Math.round(w)}px`, height: `${Math.round(h)}px` }
})
const previewFrameStyle = computed(() => {
  const ratio = (scene.value?.width || 1280) / (scene.value?.height || 720)
  const w = Math.min(window.innerWidth - 120, (window.innerHeight - 190) * ratio)
  return { width: `${Math.max(320, Math.round(w))}px`, height: `${Math.max(180, Math.round(w / ratio))}px` }
})
const noteDraft = computed({
  get: () => notes[String(pageNo.value)] || '',
  set: (value) => { notes[String(pageNo.value)] = value; markDirty() }
})
const filteredAssets = computed(() => assetFilter.value ? assets.value.filter((a) => a.type === assetFilter.value) : assets.value)
const filteredComments = computed(() => commentFilterCurrent.value ? comments.value.filter((c) => Number(c.pageNo) === pageNo.value) : comments.value)
const diffPages = computed(() => (diffData.value?.pages || []).filter((p) => p.status !== 'same'))
const templatePreviews = computed(() => TEMPLATES.map((tpl) => {
  const pageData = tpl.build(themeOf(templateTheme.value))
  return { ...tpl, scene: { width: 1280, height: 720, pages: [pageData] } }
}))
const assetAccept = computed(() => {
  if (assetUploadType.value === 'image') return 'image/*'
  if (assetUploadType.value === 'audio') return 'audio/*'
  if (assetUploadType.value === 'video') return 'video/*'
  return 'image/*,audio/*,video/*'
})

// ---------------- 基础 ----------------
const clearReactive = (obj) => { Object.keys(obj).forEach((k) => { delete obj[k] }) }
const typeName = (type) => ELEMENT_TYPE_NAME[type] || '元素'
const typeIcon = (type) => ({ text: 'T', image: '▧', shape: '◆', line: '—', highlight: '▮', mask: '▦', audio: '♪', video: '▶', quiz: '?' }[type] || '•')
const shortText = (text) => {
  const s = String(text || '').replace(/\s+/g, ' ').trim()
  return s.length > 14 ? s.slice(0, 14) + '…' : s
}
const letterOf = (idx) => String.fromCharCode(65 + Number(idx || 0))
const formatTime = (v) => String(v || '').slice(5, 16).replace('T', ' ')
const roleName = (role) => ({ BOSS: '校长', TEACHER: '老师', SALES: '顾问', PLATFORM_ADMIN: '平台管理员' }[role] || '同事')
const elementSrc = (el) => resolveElementSrc(el, { versionId: data.value?.versionId, playToken: data.value?.playToken })
const pageQuizCount = (p) => (p?.elements || []).filter((el) => el.type === 'quiz').length
const commentCount = (no) => comments.value.filter((c) => Number(c.pageNo) === no).length

const measureStage = () => {
  if (!stageEl.value) return
  stageSize.w = Math.max(200, stageEl.value.clientWidth)
  stageSize.h = Math.max(140, stageEl.value.clientHeight)
}
const observeStage = () => {
  measureStage()
  if (!stageEl.value) return
  if (stageObserver) stageObserver.disconnect()
  stageObserver = new ResizeObserver(measureStage)
  stageObserver.observe(stageEl.value)
}

const syncDrafts = (res) => {
  clearReactive(notes)
  Object.assign(notes, res.notes || {})
  summaryDraft.value = res.summary || ''
}
const applyEditResult = (res, keepIndex = pageIndex.value, clearHistory = true) => {
  if (!res) return
  const nextScene = normalizeScene(res.scene) || scene.value
  data.value = { ...(data.value || {}), ...res, scene: nextScene }
  scene.value = nextScene
  syncDrafts(res)
  pageIndex.value = clamp(keepIndex ?? 0, 0, Math.max(0, nextScene.pages.length - 1))
  selectedIds.value = []
  primaryId.value = null
  dirty.value = false
  saveStatus.value = 'saved'
  lastSavedAt.value = new Date().toTimeString().slice(0, 5)
  if (clearHistory) { undoStack.value = []; redoStack.value = [] }
  nextTick(measureStage)
}

const load = async () => {
  if (!props.versionId) return
  loading.value = true
  data.value = null
  scene.value = null
  conflict.value = false
  aiResult.value = null
  aiSource.value = ''
  diffData.value = null
  try {
    const res = await api.editCoursewareVersion(props.versionId)
    data.value = res
    scene.value = normalizeScene(res.scene)
    pageIndex.value = 0
    syncDrafts(res)
    selectedIds.value = []
    primaryId.value = null
    undoStack.value = []
    redoStack.value = []
    dirty.value = false
    saveStatus.value = 'saved'
    sideTab.value = 'props'
    await nextTick()
    observeStage()
    loadAssets().catch(() => {})
    loadComments().catch(() => {})
  } catch (e) {
    notify(e.message)
    emit('close')
  } finally {
    loading.value = false
  }
}

// ---------------- 保存 / 自动保存 ----------------
const cleanNotes = () => {
  const out = {}
  Object.keys(notes).forEach((k) => {
    const v = String(notes[k] || '').trim()
    if (v) out[k] = v
  })
  return out
}
const buildPayload = () => ({
  summary: summaryDraft.value,
  notes: cleanNotes(),
  scene: clone(scene.value),
  revision: data.value?.revision ?? 0
})
const scheduleAutosave = () => {
  if (autosaveTimer) clearTimeout(autosaveTimer)
  if (!props.visible || conflict.value) return
  autosaveTimer = setTimeout(() => {
    if (dirty.value && !saving.value && !working.value && !conflict.value) saveScene(true)
  }, 2600)
}
const markDirty = () => {
  dirty.value = true
  if (!conflict.value) saveStatus.value = 'dirty'
  scheduleAutosave()
}
const saveScene = async (silent) => {
  if (!data.value || !scene.value || saving.value) return false
  if (conflict.value) return false
  saving.value = true
  saveStatus.value = 'saving'
  try {
    const payload = buildPayload()
    const res = await api.saveCoursewareContent(data.value.versionId, payload)
    data.value.revision = res.revision ?? ((data.value.revision || 0) + 1)
    data.value.summary = payload.summary
    data.value.notes = payload.notes
    dirty.value = false
    saveStatus.value = 'saved'
    lastSavedAt.value = new Date().toTimeString().slice(0, 5)
    if (!silent) {
      notify('已保存到当前改版版本')
      emit('saved')
    }
    return true
  } catch (e) {
    const msg = String(e.message || '')
    if (msg.includes('已被其他人修改') || msg.includes('请刷新')) {
      conflict.value = true
      conflictMsg.value = msg
      saveStatus.value = 'error'
    } else {
      saveStatus.value = 'error'
      notify(msg || '保存失败')
    }
    return false
  } finally {
    saving.value = false
  }
}
const persistIfDirty = async () => {
  if (!dirty.value) return true
  return saveScene(true)
}
const saveOnly = async () => {
  if (!data.value || saving.value) return
  const ok = await saveScene(false)
  if (!ok && !conflict.value) notify('保存失败，请稍后重试')
}
const saveAndSubmit = async () => {
  if (!data.value || saving.value || submitting.value) return
  if (!summaryDraft.value.trim()) {
    sideTab.value = 'note'
    notify('请先在「备注」里写明本次改版内容')
    return
  }
  const ok = await saveScene(true)
  if (!ok) {
    notify(conflict.value ? '存在保存冲突，请先刷新版本' : '保存失败，请稍后重试')
    return
  }
  submitting.value = true
  try {
    await api.submitCourseware(data.value.versionId)
    notify('已保存并提交教研审核')
    emit('saved')
    emit('close')
  } catch (e) {
    notify(e.message)
  } finally {
    submitting.value = false
  }
}
let closing = false
const close = async () => {
  if (closing) return
  closing = true
  try {
    if (dirty.value && data.value && !conflict.value) {
      const ok = await saveScene(true)
      if (!ok && !window.confirm('自动保存失败，仍要退出吗？未保存的修改会丢失。')) return
      if (ok) emit('saved')
    } else if (conflict.value && dirty.value) {
      if (!window.confirm('当前存在版本冲突，退出会丢失本地未保存修改，确定退出吗？')) return
    }
    emit('close')
  } finally {
    closing = false
  }
}
const reloadLatest = async () => {
  conflict.value = false
  dirty.value = false
  await load()
}
const copyLocalBackup = async () => {
  try {
    await navigator.clipboard.writeText(JSON.stringify({ summary: summaryDraft.value, notes: cleanNotes(), scene: scene.value }))
    notify('已复制本地备份 JSON 到剪贴板')
  } catch (e) {
    notify('复制失败，请手动截图或导出备份')
  }
}

// ---------------- 历史记录 ----------------
const snapshotNow = () => JSON.stringify({ scene: scene.value, notes: { ...notes }, summary: summaryDraft.value })
let pendingSnapshot = null
const pushSnapshot = (snap) => {
  if (!snap || undoStack.value[undoStack.value.length - 1] === snap) return
  undoStack.value.push(snap)
  if (undoStack.value.length > 50) undoStack.value.shift()
  redoStack.value = []
}
const pushHistory = () => {
  if (!scene.value) return
  pendingSnapshot = null
  pushSnapshot(snapshotNow())
}
// 输入框聚焦时只记录快照，首次真正输入时才入撤销栈，避免“点一下输入框”产生空撤销步
const beginEdit = () => { pendingSnapshot = snapshotNow() }
const markFieldDirty = () => {
  if (pendingSnapshot) {
    const snap = pendingSnapshot
    pendingSnapshot = null
    pushSnapshot(snap)
  }
  markDirty()
}
const restoreSnapshot = (json) => {
  pendingSnapshot = null
  const snap = JSON.parse(json)
  scene.value = snap.scene
  clearReactive(notes)
  Object.assign(notes, snap.notes || {})
  summaryDraft.value = snap.summary || ''
  pageIndex.value = clamp(pageIndex.value, 0, Math.max(0, scene.value.pages.length - 1))
  selectedIds.value = []
  primaryId.value = null
  markDirty()
}
const undo = () => {
  if (!undoStack.value.length || saving.value || conflict.value) return
  const current = snapshotNow()
  const prev = undoStack.value.pop()
  redoStack.value.push(current)
  restoreSnapshot(prev)
}
const redo = () => {
  if (!redoStack.value.length || saving.value || conflict.value) return
  const current = snapshotNow()
  const next = redoStack.value.pop()
  undoStack.value.push(current)
  restoreSnapshot(next)
}

// ---------------- 页面切换与结构操作 ----------------
const gotoPage = (idx) => {
  if (!scene.value) return
  pageIndex.value = clamp(idx, 0, scene.value.pages.length - 1)
  selectedIds.value = []
  primaryId.value = null
  openMenu.value = null
}
const applyTheme = (key) => {
  if (!scene.value) return
  pushHistory()
  const theme = themeOf(key)
  scene.value.theme = key
  scene.value.pages.forEach((p) => {
    if (p.background?.type !== 'image') {
      p.background = { ...(p.background || {}), type: 'gradient', color: theme.bg[0], color2: theme.bg[1], angle: p.background?.angle || '135' }
    }
  })
  markDirty()
  notify(`已切换主题：${theme.name}`)
}
const setPageBg = (type) => {
  if (!page.value) return
  pushHistory()
  const theme = themeOf(scene.value.theme)
  if (type === 'image') {
    page.value.background = { ...(page.value.background || {}), type: 'image' }
  } else if (type === 'gradient') {
    page.value.background = { type: 'gradient', color: page.value.background?.color || theme.bg[0], color2: page.value.background?.color2 || theme.bg[1], angle: page.value.background?.angle || '135' }
  } else {
    page.value.background = { ...(page.value.background || {}), type: 'color', color: page.value.background?.color || theme.bg[0] }
  }
  markDirty()
}
const runPageOp = async (fn, msg, nextIndex) => {
  if (!data.value || working.value) return
  working.value = true
  try {
    const ok = await persistIfDirty()
    if (!ok) return
    const res = await fn()
    applyEditResult(res, nextIndex ?? pageIndex.value)
    notify(msg)
    emit('saved')
  } catch (e) {
    notify(e.message)
  } finally {
    working.value = false
  }
}
const movePageBy = (delta) => {
  if (!data.value || working.value) return
  const target = pageIndex.value + delta
  if (target < 0 || target >= total.value) return
  const order = scene.value.pages.map((_, i) => i + 1)
  const [moved] = order.splice(pageIndex.value, 1)
  order.splice(target, 0, moved)
  runPageOp(() => api.reorderCoursewarePages(data.value.versionId, order), delta < 0 ? '已上移' : '已下移', target)
}
const onPageDragStart = (idx, event) => {
  dragPageIndex.value = idx
  event.dataTransfer.effectAllowed = 'move'
  event.dataTransfer.setData('text/plain', String(idx))
}
const onPageDrop = (targetIdx) => {
  const from = dragPageIndex.value
  dragPageIndex.value = -1
  if (from < 0 || from === targetIdx) return
  const order = scene.value.pages.map((_, i) => i + 1)
  const [moved] = order.splice(from, 1)
  order.splice(targetIdx, 0, moved)
  runPageOp(() => api.reorderCoursewarePages(data.value.versionId, order), '已调整页序', targetIdx)
}
const duplicatePage = () => runPageOp(() => api.duplicateCoursewarePage(data.value.versionId, pageNo.value), '已复制本页', pageIndex.value + 1)
const deletePage = () => {
  if (total.value <= 1) { notify('课件至少保留 1 页'); return }
  if (!window.confirm(`删除第 ${pageNo.value} 页？该页元素、备注与批注会一起移除。`)) return
  runPageOp(() => api.deleteCoursewarePage(data.value.versionId, pageNo.value), '已删除本页', Math.min(pageIndex.value, total.value - 2))
}
const pickReplaceImage = () => replaceImageInput.value?.click()
const onReplaceImage = async (event) => {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file || !data.value) return
  if (!window.confirm('替换为图片页会清空本页元素，确定继续吗？')) return
  runPageOp(() => api.replaceCoursewarePage(data.value.versionId, pageNo.value, file), '已替换为图片页', pageIndex.value)
}
const pickAddImage = () => addImageInput.value?.click()
const onAddImage = async (event) => {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file || !data.value) return
  const insertIndex = pageIndex.value + 2
  runPageOp(() => api.uploadCoursewarePage(data.value.versionId, file, insertIndex), '已新增图片页', Math.min(pageIndex.value + 1, total.value))
}

// ---------------- 模板 ----------------
const openTemplateModal = () => {
  templateTheme.value = scene.value?.theme || 'classroom'
  templateOpen.value = true
}
const createFromTemplate = async (tpl) => {
  if (!data.value || working.value) return
  const pageData = tpl.build(themeOf(templateTheme.value))
  const title = plainPageTitle(pageData)
  const bullets = pageBullets(pageData)
  const insertIndex = pageIndex.value + 2
  templateOpen.value = false
  await runPageOp(() => api.addCoursewareStructuredPage(data.value.versionId, {
    index: insertIndex, title, bullets, layout: pageData.layout, page: pageData
  }), `已新增「${tpl.name}」`, Math.min(pageIndex.value + 1, total.value))
}

// ---------------- 元素操作 ----------------
const pushElement = (el, opts = {}) => {
  if (!page.value) return
  pushHistory()
  const maxZ = page.value.elements.reduce((m, e) => Math.max(m, e.z || 0), 0)
  el.z = maxZ + 1
  page.value.elements.push(el)
  selectedIds.value = [el.id]
  primaryId.value = el.id
  if (opts.tab !== false) sideTab.value = 'props'
  markDirty()
  return el
}
const centerPos = (w, h) => ({ x: round1((100 - w) / 2), y: round1((100 - h) / 2) })
const addTextAtCenter = () => {
  const theme = themeOf(scene.value?.theme)
  const imageBg = page.value?.background?.type === 'image'
  const pos = centerPos(42, 10)
  const el = newText({
    ...pos, w: 42, h: 10, text: '点击输入文字', fontSize: 3.4,
    color: imageBg ? '#FFFFFF' : theme.text,
    bg: imageBg ? '#0F172A' : '',
    align: imageBg ? 'center' : 'left',
    valign: 'middle'
  })
  pushElement(el)
}
const addShapeElement = (shape) => {
  openMenu.value = null
  const theme = themeOf(scene.value?.theme)
  const pos = centerPos(24, 15)
  pushElement(newShape({ ...pos, shape, fill: theme.accent, opacity: shape === 'rect' ? 0.9 : 1 }))
}
const addLineElement = () => {
  const theme = themeOf(scene.value?.theme)
  pushElement(newLine({ x: 30, y: 50, w: 40, h: 1, stroke: theme.accent }))
}
const addHighlightElement = () => {
  const pos = centerPos(30, 6)
  pushElement(newHighlight({ ...pos, fill: '#FDE68A' }), { tab: false })
}
const addMaskElement = () => {
  const pos = centerPos(42, 28)
  pushElement(newMask({ ...pos, fill: '#0B1114', opacity: 0.55 }), { tab: false })
}
const addQuizElement = () => {
  openMenu.value = null
  const pos = centerPos(84, 46)
  pushElement(newQuiz({ ...pos }))
}
const insertSubjectTool = (key) => {
  openMenu.value = null
  if (!page.value) return
  const elements = buildSubjectTool(key, scene.value.theme)
  if (!elements.length) return
  pushHistory()
  const baseZ = page.value.elements.reduce((m, e) => Math.max(m, e.z || 0), 0)
  elements.forEach((el, i) => {
    el.z = baseZ + i + 1
    page.value.elements.push(el)
  })
  selectedIds.value = elements.map((e) => e.id)
  primaryId.value = elements[elements.length - 1].id
  markDirty()
  notify(`已插入学科工具：${SUBJECT_TOOLS.find((t) => t.key === key)?.name || ''}`)
}

const typeDefaults = (type) => {
  const theme = themeOf(scene.value?.theme)
  if (type === 'audio') return { w: 34, h: 9, ...centerPos(34, 9) }
  if (type === 'video') return { w: 42, h: 34, ...centerPos(42, 34) }
  return { w: 34, h: 38, ...centerPos(34, 38) }
}
const insertAsset = (asset) => {
  if (!asset || !page.value) return
  if (asset.type === 'image') {
    pushElement(newImage({ ...typeDefaults('image'), assetId: asset.id, fit: 'contain', name: asset.name }))
  } else {
    pushElement(newMedia(asset.type, { ...typeDefaults(asset.type), assetId: asset.id, label: asset.name, mime: asset.mime }))
  }
  notify('已插入当前页，可拖动调整位置和大小')
}

// ---------------- 素材库 ----------------
const loadAssets = async () => {
  assets.value = await api.coursewareAssets()
}
const pickAssetUpload = (mode, targetId, type) => {
  openMenu.value = null
  assetUploadMode.value = mode
  assetUploadTarget.value = targetId
  assetUploadType.value = type || ''
  nextTick(() => assetUploadInput.value?.click())
}
const onAssetFile = async (event) => {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file || !data.value) return
  working.value = true
  try {
    const asset = await api.uploadCoursewareAsset(file, data.value.coursewareId)
    await loadAssets()
    if (assetUploadMode.value === 'replace' && assetUploadTarget.value) {
      const target = page.value?.elements.find((el) => el.id === assetUploadTarget.value)
      if (target) {
        pushHistory()
        target.assetId = asset.id
        target.mediaRef = null
        if (target.type === 'image') target.name = asset.name
        if (target.type === 'audio' || target.type === 'video') { target.label = asset.name; target.mime = asset.mime }
        markDirty()
        notify('已替换素材')
      }
    } else {
      insertAsset(asset)
    }
    sideTab.value = 'assets'
  } catch (e) {
    notify(e.message)
  } finally {
    working.value = false
  }
}
const removeAsset = async (asset) => {
  if (!window.confirm(`删除素材「${asset.name}」？已使用它的页面元素会显示为占位。`)) return
  try {
    await api.deleteCoursewareAsset(asset.id)
    assets.value = assets.value.filter((a) => a.id !== asset.id)
    notify('已删除素材')
  } catch (e) {
    notify(e.message)
  }
}

// ---------------- 选择与变换 ----------------
const frameRect = () => pageFrame.value?.getBoundingClientRect()
const clearSelection = () => { selectedIds.value = []; primaryId.value = null; openMenu.value = null }
const selectOnly = (id) => { selectedIds.value = [id]; primaryId.value = id }
const selectLayer = (el, event) => {
  if (event.shiftKey || event.ctrlKey || event.metaKey) {
    if (selectedIds.value.includes(el.id)) selectedIds.value = selectedIds.value.filter((id) => id !== el.id)
    else selectedIds.value = [...selectedIds.value, el.id]
    primaryId.value = el.id
  } else {
    selectOnly(el.id)
  }
}
const hitElementAt = (clientX, clientY) => {
  const rect = frameRect()
  if (!rect || !page.value) return null
  const px = clientX - rect.left
  const py = clientY - rect.top
  const list = [...page.value.elements].filter((el) => el.visible !== false).sort((a, b) => (b.z || 0) - (a.z || 0))
  for (const el of list) {
    const cx = ((el.x + el.w / 2) / 100) * rect.width
    const cy = ((el.y + el.h / 2) / 100) * rect.height
    const angle = -((el.rotate || 0) * Math.PI) / 180
    const dx = px - cx
    const dy = py - cy
    const lx = dx * Math.cos(angle) - dy * Math.sin(angle)
    const ly = dx * Math.sin(angle) + dy * Math.cos(angle)
    const hw = (el.w / 100) * rect.width / 2 + 3
    const hh = (el.h / 100) * rect.height / 2 + 3
    if (Math.abs(lx) <= hw && Math.abs(ly) <= hh) return el
  }
  return null
}
const onFrameDown = (event) => {
  if (event.button !== 0) return
  openMenu.value = null
  const hit = hitElementAt(event.clientX, event.clientY)
  if (hit) {
    if (event.shiftKey) {
      if (selectedIds.value.includes(hit.id)) selectedIds.value = selectedIds.value.filter((id) => id !== hit.id)
      else selectedIds.value = [...selectedIds.value, hit.id]
      primaryId.value = hit.id
    } else if (!selectedIds.value.includes(hit.id)) {
      selectOnly(hit.id)
    } else {
      primaryId.value = hit.id
    }
    if (!hit.locked) startMove(event, hit)
  } else {
    if (!event.shiftKey) clearSelection()
    startMarquee(event)
  }
}
const onFrameDblClick = (event) => {
  const hit = hitElementAt(event.clientX, event.clientY)
  if (!hit) return
  selectOnly(hit.id)
  sideTab.value = 'props'
  if (hit.type === 'text') nextTick(() => document.getElementById('ce-prop-text')?.focus())
}

const selBoxStyle = (el) => ({
  left: `${el.x}%`, top: `${el.y}%`, width: `${el.w}%`, height: `${el.h}%`,
  transform: `rotate(${el.rotate || 0}deg)`
})
const marqueeStyle = computed(() => marquee.value ? {
  left: `${marquee.value.x}%`, top: `${marquee.value.y}%`,
  width: `${marquee.value.w}%`, height: `${marquee.value.h}%`
} : {})
const guideStyle = (g) => g.axis === 'v'
  ? { left: `${g.pos}%`, top: 0, width: '1px', height: '100%' }
  : { top: `${g.pos}%`, left: 0, height: '1px', width: '100%' }

const computeSnap = (el, orig, dx, dy) => {
  const rect = frameRect()
  if (!rect) return { dx, dy }
  const threshold = 1.2
  const xTargets = [0, 50, 100]
  const yTargets = [0, 50, 100]
  page.value.elements.forEach((other) => {
    if (other.id === el.id || other.visible === false) return
    xTargets.push(other.x, other.x + other.w / 2, other.x + other.w)
    yTargets.push(other.y, other.y + other.h / 2, other.y + other.h)
  })
  const nextGuides = []
  const snapAxis = (start, size, delta, targets, axis) => {
    const candidates = [
      { value: start + delta, offset: 0 },
      { value: start + size / 2 + delta, offset: size / 2 },
      { value: start + size + delta, offset: size }
    ]
    let best = null
    candidates.forEach((c) => {
      targets.forEach((t) => {
        const diff = t - c.value
        if (Math.abs(diff) <= threshold && (!best || Math.abs(diff) < Math.abs(best.diff))) best = { diff, target: t }
      })
    })
    if (best) {
      nextGuides.push({ axis, pos: best.target })
      return delta + best.diff
    }
    return delta
  }
  const nx = snapAxis(orig.x, orig.w, dx, xTargets, 'v')
  const ny = snapAxis(orig.y, orig.h, dy, yTargets, 'h')
  guides.value = nextGuides
  return { dx: nx, dy: ny }
}
const bindPointer = (onMove, onUp) => {
  const move = (ev) => onMove(ev)
  const up = (ev) => {
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    window.removeEventListener('pointercancel', up)
    onUp?.(ev)
  }
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
  window.addEventListener('pointercancel', up)
}
const startMove = (event, el) => {
  if (el.locked || !page.value) return
  event.preventDefault()
  const rect = frameRect()
  if (!rect) return
  const moving = selectedIds.value.includes(el.id)
    ? page.value.elements.filter((e) => selectedIds.value.includes(e.id) && !e.locked)
    : [el]
  const startX = event.clientX
  const startY = event.clientY
  const origins = moving.map((e) => ({ el: e, x: e.x, y: e.y, w: e.w, h: e.h }))
  let started = false
  bindPointer((ev) => {
    const dxPx = ev.clientX - startX
    const dyPx = ev.clientY - startY
    if (!started) {
      if (Math.hypot(dxPx, dyPx) < 2) return
      started = true
      pushHistory()
    }
    let dx = (dxPx / rect.width) * 100
    let dy = (dyPx / rect.height) * 100
    if (origins.length === 1) {
      const snapped = computeSnap(el, origins[0], dx, dy)
      dx = snapped.dx
      dy = snapped.dy
    } else {
      guides.value = []
    }
    origins.forEach((o) => {
      o.el.x = round1(clamp(o.x + dx, 0, 100 - o.w))
      o.el.y = round1(clamp(o.y + dy, 0, 100 - o.h))
    })
    markDirty()
  }, () => { guides.value = []; marquee.value = null })
}
const startResize = (event, el, handle) => {
  if (el.locked) return
  event.preventDefault()
  event.stopPropagation()
  const rect = frameRect()
  if (!rect) return
  const startX = event.clientX
  const startY = event.clientY
  const orig = { x: el.x, y: el.y, w: el.w, h: el.h }
  const angle = ((el.rotate || 0) * Math.PI) / 180
  let started = false
  bindPointer((ev) => {
    const dxPx = ev.clientX - startX
    const dyPx = ev.clientY - startY
    if (!started) {
      if (Math.hypot(dxPx, dyPx) < 2) return
      started = true
      pushHistory()
    }
    const cos = Math.cos(angle)
    const sin = Math.sin(angle)
    const ldx = ((dxPx * cos + dyPx * sin) / rect.width) * 100
    const ldy = ((-dxPx * sin + dyPx * cos) / rect.height) * 100
    let x = orig.x
    let y = orig.y
    let w = orig.w
    let h = orig.h
    if (handle.includes('e')) w = orig.w + ldx
    if (handle.includes('w')) { w = orig.w - ldx; x = orig.x + ldx }
    if (handle.includes('s')) h = orig.h + ldy
    if (handle.includes('n')) { h = orig.h - ldy; y = orig.y + ldy }
    w = clamp(w, 2, 100)
    h = clamp(h, 2, 100)
    x = clamp(x, 0, 100 - w)
    y = clamp(y, 0, 100 - h)
    el.x = round1(x)
    el.y = round1(y)
    el.w = round1(w)
    el.h = round1(h)
    markDirty()
  })
}
const normalizeAngle = (a) => {
  let v = a % 360
  if (v > 180) v -= 360
  if (v <= -180) v += 360
  return v
}
const startRotate = (event, el) => {
  if (el.locked) return
  event.preventDefault()
  event.stopPropagation()
  const rect = frameRect()
  if (!rect) return
  const cx = ((el.x + el.w / 2) / 100) * rect.width
  const cy = ((el.y + el.h / 2) / 100) * rect.height
  const startAngle = Math.atan2(event.clientY - rect.top - cy, event.clientX - rect.left - cx)
  const orig = el.rotate || 0
  let started = false
  bindPointer((ev) => {
    if (!started) { started = true; pushHistory() }
    const angle = Math.atan2(ev.clientY - rect.top - cy, ev.clientX - rect.left - cx)
    let deg = orig + ((angle - startAngle) * 180) / Math.PI
    if (ev.shiftKey) deg = Math.round(deg / 15) * 15
    el.rotate = round1(normalizeAngle(deg))
    markDirty()
  })
}
const startMarquee = (event) => {
  const rect = frameRect()
  if (!rect) return
  const sx = clamp(event.clientX - rect.left, 0, rect.width)
  const sy = clamp(event.clientY - rect.top, 0, rect.height)
  let started = false
  const shift = event.shiftKey
  bindPointer((ev) => {
    const cx = clamp(ev.clientX - rect.left, 0, rect.width)
    const cy = clamp(ev.clientY - rect.top, 0, rect.height)
    if (!started && Math.hypot(cx - sx, cy - sy) < 4) return
    started = true
    const x = Math.min(sx, cx)
    const y = Math.min(sy, cy)
    const w = Math.abs(cx - sx)
    const h = Math.abs(cy - sy)
    marquee.value = { x: (x / rect.width) * 100, y: (y / rect.height) * 100, w: (w / rect.width) * 100, h: (h / rect.height) * 100 }
    const x2 = (x + w) / rect.width * 100
    const y2 = (y + h) / rect.height * 100
    const hits = page.value.elements.filter((el) => {
      if (el.visible === false) return false
      const ecx = el.x + el.w / 2
      const ecy = el.y + el.h / 2
      return ecx >= marquee.value.x && ecx <= x2 && ecy >= marquee.value.y && ecy <= y2
        || (el.x < x2 && el.x + el.w > marquee.value.x && el.y < y2 && el.y + el.h > marquee.value.y)
    }).map((el) => el.id)
    selectedIds.value = shift ? Array.from(new Set([...selectedIds.value, ...hits])) : hits
    primaryId.value = hits[hits.length - 1] || null
  }, () => { marquee.value = null })
}

// ---------------- 元素编辑操作 ----------------
const applyTextPreset = (preset) => {
  if (!primary.value) return
  pushHistory()
  primary.value.color = preset.color
  primary.value.bg = preset.bg
  primary.value.bold = !!preset.bold
  markDirty()
}
const addQuizOption = (el) => {
  if (el.options.length >= 6) return
  pushHistory()
  el.options.push(`选项 ${letterOf(el.options.length)}`)
  markDirty()
}
const removeQuizOption = (el, idx) => {
  if (el.options.length <= 2) return
  pushHistory()
  el.options.splice(idx, 1)
  if (el.answer >= el.options.length) el.answer = el.options.length - 1
  markDirty()
}
const copySelected = () => {
  if (!selectedElements.value.length) return
  clipboard.value = clone(selectedElements.value)
  notify(`已复制 ${clipboard.value.length} 个元素`)
}
const pasteClipboard = () => {
  if (!clipboard.value.length || !page.value) return
  pushHistory()
  const baseZ = page.value.elements.reduce((m, e) => Math.max(m, e.z || 0), 0)
  const pasted = clipboard.value.map((src, i) => {
    const el = { ...clone(src), id: uid(), x: clamp(src.x + 1.8, 0, 100 - src.w), y: clamp(src.y + 1.8, 0, 100 - src.h), z: baseZ + i + 1, locked: false }
    page.value.elements.push(el)
    return el
  })
  selectedIds.value = pasted.map((e) => e.id)
  primaryId.value = pasted[pasted.length - 1].id
  markDirty()
  notify('已粘贴')
}
const duplicateSelected = () => {
  if (!selectedElements.value.length || !page.value) return
  pushHistory()
  const baseZ = page.value.elements.reduce((m, e) => Math.max(m, e.z || 0), 0)
  const copies = selectedElements.value.map((src, i) => {
    const el = { ...clone(src), id: uid(), x: clamp(src.x + 1.8, 0, 100 - src.w), y: clamp(src.y + 1.8, 0, 100 - src.h), z: baseZ + i + 1, locked: false }
    page.value.elements.push(el)
    return el
  })
  selectedIds.value = copies.map((e) => e.id)
  primaryId.value = copies[copies.length - 1].id
  markDirty()
}
const deleteSelected = () => {
  if (!selectedElements.value.length || !page.value) return
  const ids = new Set(selectedElements.value.filter((e) => !e.locked).map((e) => e.id))
  if (!ids.size) { notify('已锁定的元素不能删除，请先解锁'); return }
  pushHistory()
  page.value.elements = page.value.elements.filter((e) => !ids.has(e.id))
  selectedIds.value = []
  primaryId.value = null
  markDirty()
}
const toggleLockSelected = () => {
  if (!selectedElements.value.length) return
  pushHistory()
  const target = !selectedElements.value.every((e) => e.locked)
  selectedElements.value.forEach((e) => { e.locked = target })
  markDirty()
}
const normalizeZ = (p) => {
  const sorted = [...p.elements].sort((a, b) => (a.z || 0) - (b.z || 0))
  sorted.forEach((el, i) => { el.z = i + 1 })
  p.elements = sorted
}
const moveLayer = (dir) => {
  if (!page.value || !selectedElements.value.length) return
  pushHistory()
  const sorted = [...page.value.elements].sort((a, b) => (a.z || 0) - (b.z || 0))
  const selectedSet = new Set(selectedIds.value)
  let next = sorted
  if (dir === 'top') {
    next = [...sorted.filter((e) => !selectedSet.has(e.id)), ...sorted.filter((e) => selectedSet.has(e.id))]
  } else if (dir === 'bottom') {
    next = [...sorted.filter((e) => selectedSet.has(e.id)), ...sorted.filter((e) => !selectedSet.has(e.id))]
  } else if (dir === 'up') {
    for (let i = next.length - 2; i >= 0; i--) {
      if (selectedSet.has(next[i].id) && !selectedSet.has(next[i + 1].id)) {
        const tmp = next[i]; next[i] = next[i + 1]; next[i + 1] = tmp
      }
    }
  } else if (dir === 'down') {
    for (let i = 1; i < next.length; i++) {
      if (selectedSet.has(next[i].id) && !selectedSet.has(next[i - 1].id)) {
        const tmp = next[i]; next[i] = next[i - 1]; next[i - 1] = tmp
      }
    }
  }
  page.value.elements = next
  next.forEach((el, i) => { el.z = i + 1 })
  markDirty()
}
const alignSelected = (mode) => {
  openMenu.value = null
  const els = selectedElements.value.filter((e) => !e.locked)
  if (!els.length) return
  pushHistory()
  if (els.length === 1) {
    const el = els[0]
    if (mode === 'left') el.x = 0
    if (mode === 'hcenter') el.x = round1((100 - el.w) / 2)
    if (mode === 'right') el.x = round1(100 - el.w)
    if (mode === 'top') el.y = 0
    if (mode === 'vcenter') el.y = round1((100 - el.h) / 2)
    if (mode === 'bottom') el.y = round1(100 - el.h)
  } else {
    const minX = Math.min(...els.map((e) => e.x))
    const maxX = Math.max(...els.map((e) => e.x + e.w))
    const minY = Math.min(...els.map((e) => e.y))
    const maxY = Math.max(...els.map((e) => e.y + e.h))
    els.forEach((el) => {
      if (mode === 'left') el.x = round1(minX)
      if (mode === 'hcenter') el.x = round1((minX + maxX - el.w) / 2)
      if (mode === 'right') el.x = round1(maxX - el.w)
      if (mode === 'top') el.y = round1(minY)
      if (mode === 'vcenter') el.y = round1((minY + maxY - el.h) / 2)
      if (mode === 'bottom') el.y = round1(maxY - el.h)
    })
  }
  markDirty()
}
const distribute = (axis) => {
  openMenu.value = null
  const els = selectedElements.value.filter((e) => !e.locked)
  if (els.length < 3) return
  pushHistory()
  if (axis === 'h') {
    const sorted = [...els].sort((a, b) => a.x - b.x)
    const first = sorted[0]
    const last = sorted[sorted.length - 1]
    const totalGap = (last.x + last.w) - first.x - sorted.reduce((s, e) => s + e.w, 0)
    const gap = totalGap / (sorted.length - 1)
    let cursor = first.x + first.w + gap
    for (let i = 1; i < sorted.length - 1; i++) {
      sorted[i].x = round1(cursor)
      cursor += sorted[i].w + gap
    }
  } else {
    const sorted = [...els].sort((a, b) => a.y - b.y)
    const first = sorted[0]
    const last = sorted[sorted.length - 1]
    const totalGap = (last.y + last.h) - first.y - sorted.reduce((s, e) => s + e.h, 0)
    const gap = totalGap / (sorted.length - 1)
    let cursor = first.y + first.h + gap
    for (let i = 1; i < sorted.length - 1; i++) {
      sorted[i].y = round1(cursor)
      cursor += sorted[i].h + gap
    }
  }
  markDirty()
}

// ---------------- 评论 ----------------
const loadComments = async (force) => {
  if (!data.value || (comments.value.length && !force)) return
  comments.value = await api.coursewareComments(data.value.versionId)
}
const loadMentionUsers = async () => {
  if (!data.value || mentionUsers.value.length) return
  try { mentionUsers.value = await api.coursewareMentionUsers(data.value.versionId) } catch (e) { /* 忽略 */ }
}
const toggleMentionPicker = async () => {
  mentionOpen.value = !mentionOpen.value
  if (mentionOpen.value) await loadMentionUsers()
}
const pickMention = (user) => {
  if (!selectedMentions.value.some((u) => u.id === user.id)) selectedMentions.value.push(user)
  const token = `@${user.name} `
  if (!commentText.value.includes(token)) commentText.value = (commentText.value ? commentText.value.trimEnd() + ' ' : '') + token
  mentionOpen.value = false
}
const removeMention = (user) => {
  selectedMentions.value = selectedMentions.value.filter((u) => u.id !== user.id)
  commentText.value = commentText.value.replace(`@${user.name} `, '')
}
const submitComment = async () => {
  if (!data.value || commentSubmitting.value) return
  const content = commentText.value.trim()
  if (!content) { notify('请先输入评论内容'); return }
  commentSubmitting.value = true
  try {
    const created = await api.addCoursewareComment(data.value.versionId, {
      pageNo: pageNo.value,
      elementId: primaryId.value || null,
      content,
      mentions: selectedMentions.value.map((u) => u.id)
    })
    comments.value.push(created)
    commentText.value = ''
    selectedMentions.value = []
    notify('评论已发表')
  } catch (e) {
    notify(e.message)
  } finally {
    commentSubmitting.value = false
  }
}
const toggleCommentResolved = async (c) => {
  try {
    const updated = await api.resolveCoursewareComment(data.value.versionId, c.id, !c.resolved)
    const idx = comments.value.findIndex((x) => x.id === c.id)
    if (idx >= 0) comments.value[idx] = updated
  } catch (e) {
    notify(e.message)
  }
}
const removeComment = async (c) => {
  if (!window.confirm('删除这条评论？')) return
  try {
    await api.deleteCoursewareComment(data.value.versionId, c.id)
    comments.value = comments.value.filter((x) => x.id !== c.id)
    notify('已删除评论')
  } catch (e) {
    notify(e.message)
  }
}

// ---------------- AI ----------------
const toggleMenu = (name) => { openMenu.value = openMenu.value === name ? null : name }
const switchTab = (key) => {
  sideTab.value = key
  if (key === 'assets' && !assets.value.length) loadAssets().catch(() => {})
  if (key === 'comments') { loadComments().catch(() => {}); loadMentionUsers().catch(() => {}) }
  if (key === 'ai' && !aiResult.value && !aiLoading.value) runAiSuggest()
}
const openAiPanel = () => {
  sideTab.value = 'ai'
  if (!aiResult.value && !aiLoading.value) runAiSuggest()
}
const runAiSuggest = async () => {
  if (!data.value || aiLoading.value) return
  await persistIfDirty().catch(() => {})
  aiLoading.value = true
  try {
    const res = await api.aiSuggestCourseware(data.value.versionId)
    aiResult.value = res
    aiSource.value = res.source || ''
  } catch (e) {
    notify(e.message)
  } finally {
    aiLoading.value = false
  }
}
const changeTypeText = (type) => ({ NOTE: '讲授备注', OVERLAY: '页面文字', NEW_PAGE: '新增页' }[String(type || '').toUpperCase()] || '改动')
const changeSummary = (ch) => {
  const type = String(ch.type || '').toUpperCase()
  if (type === 'NOTE') return `第 ${ch.pageNo || 1} 页：${ch.content || ''}`
  if (type === 'OVERLAY') return `第 ${ch.pageNo || 1} 页：${ch.content || ''}`
  if (type === 'NEW_PAGE') {
    const bullets = (ch.bullets || []).join(' / ')
    return `第 ${ch.afterPage || total.value} 页后新增「${ch.title || '课堂补充'}」${bullets ? '：' + bullets : ''}`
  }
  return ''
}
const applySuggestion = async (sug, idx) => {
  if (!data.value || applyingSug.value !== null) return
  if (!window.confirm(`采纳「${sug.title}」并写入当前改版版本？\n采纳后仍可继续手动调整，提交审核前不会影响基线。`)) return
  const key = sug.id || idx
  applyingSug.value = key
  try {
    await persistIfDirty()
    await api.aiApplyCourseware(data.value.versionId, { title: sug.title, changes: sug.changes || [] })
    const fresh = await api.editCoursewareVersion(data.value.versionId)
    applyEditResult(fresh, pageIndex.value)
    aiResult.value = null
    aiSource.value = ''
    sideTab.value = 'note'
    notify('已采纳并写入当前改版版本，可继续调整后提交审核')
    emit('saved')
  } catch (e) {
    notify(e.message)
  } finally {
    applyingSug.value = null
  }
}
const runAiGenerate = async () => {
  if (!data.value || aiGen.loading) return
  const ok = await persistIfDirty()
  if (!ok) { notify('请先处理保存冲突'); return }
  aiGen.loading = true
  try {
    const res = await api.aiGenerateCourseware(data.value.versionId, {
      kind: aiGen.kind, pageNo: pageNo.value, topic: aiGen.topic, difficulty: aiGen.difficulty
    })
    applyEditResult(res, res.insertedPageNo ? res.insertedPageNo - 1 : pageIndex.value)
    aiGen.source = res.source || ''
    notify(res.kind === 'notes' ? '已生成并写入本页讲授备注' : `已生成${res.kind === 'exercise' ? '互动练习页' : '知识点新页'}，可继续调整`)
    emit('saved')
  } catch (e) {
    notify(e.message)
  } finally {
    aiGen.loading = false
  }
}
const runBeautify = async (theme) => {
  if (!data.value || beautifyLoading.value) return
  const ok = await persistIfDirty()
  if (!ok) { notify('请先处理保存冲突'); return }
  beautifyLoading.value = true
  try {
    const res = await api.aiBeautifyCourseware(data.value.versionId, { theme })
    applyEditResult(res, pageIndex.value)
    notify(`已一键美化：${themeOf(res.theme).name}`)
    emit('saved')
  } catch (e) {
    notify(e.message)
  } finally {
    beautifyLoading.value = false
  }
}

// ---------------- 对比 / 导出 ----------------
const loadDiff = async () => {
  if (!data.value || diffLoading.value) return
  diffLoading.value = true
  try {
    const ok = await persistIfDirty()
    if (!ok) return
    diffData.value = await api.coursewareVersionDiff(data.value.versionId)
  } catch (e) {
    notify(e.message)
  } finally {
    diffLoading.value = false
  }
}
const doExport = async (format) => {
  if (!data.value || exporting.value) return
  exporting.value = format
  try {
    const ok = await persistIfDirty()
    if (!ok) { notify('请先处理保存冲突'); return }
    const blob = await api.exportCoursewareVersion(data.value.versionId, format)
    const ext = format === 'images' ? 'zip' : format
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `${data.value.title || '课件'}-v${data.value.versionNo}.${ext}`
    document.body.appendChild(a)
    a.click()
    a.remove()
    setTimeout(() => URL.revokeObjectURL(url), 4000)
    notify(`已导出 ${format === 'images' ? '图片包' : format.toUpperCase()}`)
  } catch (e) {
    notify(e.message || '导出失败')
  } finally {
    exporting.value = ''
  }
}

// ---------------- 预览 / 全屏 ----------------
const openPreview = () => {
  previewIndex.value = pageIndex.value
  previewOpen.value = true
}
const toggleFullscreen = async () => {
  try {
    if (!document.fullscreenElement) {
      await editorEl.value?.requestFullscreen?.()
    } else {
      await document.exitFullscreen()
    }
  } catch (e) { /* 忽略 */ }
}
const onFullscreenChange = () => { isFullscreen.value = !!document.fullscreenElement }

// ---------------- 快捷键 ----------------
const onKeyDown = (event) => {
  if (!props.visible) return
  if (previewOpen.value) {
    if (event.key === 'Escape') previewOpen.value = false
    else if (event.key === 'ArrowRight' || event.key === 'PageDown') previewIndex.value = clamp(previewIndex.value + 1, 0, total.value - 1)
    else if (event.key === 'ArrowLeft' || event.key === 'PageUp') previewIndex.value = clamp(previewIndex.value - 1, 0, total.value - 1)
    return
  }
  const target = event.target
  const tag = String(target?.tagName || '').toLowerCase()
  const typing = tag === 'input' || tag === 'textarea' || tag === 'select' || target?.isContentEditable
  const mod = event.ctrlKey || event.metaKey
  if (event.key === 'Escape') {
    if (openMenu.value) openMenu.value = null
    else if (templateOpen.value) templateOpen.value = false
    else if (selectedIds.value.length) clearSelection()
    return
  }
  if (mod && event.key.toLowerCase() === 's') {
    event.preventDefault()
    saveOnly()
    return
  }
  if (typing) return
  if (mod && event.key.toLowerCase() === 'z') {
    event.preventDefault()
    if (event.shiftKey) redo(); else undo()
    return
  }
  if (mod && event.key.toLowerCase() === 'y') { event.preventDefault(); redo(); return }
  if (mod && event.key.toLowerCase() === 'c') { event.preventDefault(); copySelected(); return }
  if (mod && event.key.toLowerCase() === 'v') { event.preventDefault(); pasteClipboard(); return }
  if (mod && event.key.toLowerCase() === 'd') { event.preventDefault(); duplicateSelected(); return }
  if (mod && event.key.toLowerCase() === 'a') {
    event.preventDefault()
    if (page.value) {
      selectedIds.value = page.value.elements.map((el) => el.id)
      primaryId.value = selectedIds.value[selectedIds.value.length - 1] || null
    }
    return
  }
  if (event.key === 'Delete' || event.key === 'Backspace') { event.preventDefault(); deleteSelected(); return }
  if (event.key === 'PageDown') { event.preventDefault(); gotoPage(pageIndex.value + 1); return }
  if (event.key === 'PageUp') { event.preventDefault(); gotoPage(pageIndex.value - 1); return }
  if (event.key.startsWith('Arrow') && selectedElements.value.length) {
    event.preventDefault()
    const step = event.shiftKey ? 2 : 0.5
    pushHistory()
    selectedElements.value.forEach((el) => {
      if (el.locked) return
      if (event.key === 'ArrowLeft') el.x = round1(clamp(el.x - step, 0, 100 - el.w))
      if (event.key === 'ArrowRight') el.x = round1(clamp(el.x + step, 0, 100 - el.w))
      if (event.key === 'ArrowUp') el.y = round1(clamp(el.y - step, 0, 100 - el.h))
      if (event.key === 'ArrowDown') el.y = round1(clamp(el.y + step, 0, 100 - el.h))
    })
    markDirty()
  }
}
const onBeforeUnload = (event) => {
  if (props.visible && dirty.value) {
    event.preventDefault()
    event.returnValue = ''
  }
}
const onWindowPointerDown = (event) => {
  if (openMenu.value && !event.target?.closest?.('.ce-menu-wrap')) openMenu.value = null
  if (mentionOpen.value && !event.target?.closest?.('.ce-mention-pop') && !event.target?.closest?.('.ce-btn')) mentionOpen.value = false
}

watch(() => props.visible, (open) => {
  if (open) {
    load()
    window.addEventListener('keydown', onKeyDown)
    window.addEventListener('beforeunload', onBeforeUnload)
    window.addEventListener('pointerdown', onWindowPointerDown)
    document.addEventListener('fullscreenchange', onFullscreenChange)
  } else {
    previewOpen.value = false
    templateOpen.value = false
    if (autosaveTimer) { clearTimeout(autosaveTimer); autosaveTimer = null }
    window.removeEventListener('keydown', onKeyDown)
    window.removeEventListener('beforeunload', onBeforeUnload)
    window.removeEventListener('pointerdown', onWindowPointerDown)
    document.removeEventListener('fullscreenchange', onFullscreenChange)
  }
})
watch(() => props.versionId, (id) => {
  if (props.visible && id) load()
})

onBeforeUnmount(() => {
  if (stageObserver) stageObserver.disconnect()
  if (autosaveTimer) clearTimeout(autosaveTimer)
  window.removeEventListener('keydown', onKeyDown)
  window.removeEventListener('beforeunload', onBeforeUnload)
  window.removeEventListener('pointerdown', onWindowPointerDown)
  document.removeEventListener('fullscreenchange', onFullscreenChange)
})
</script>

<style scoped>
.cw-editor { position: fixed; inset: 0; z-index: 320; background: #10161A; color: #E8EFEC; display: flex; flex-direction: column; font-size: 12px; }
.ce-bar { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 8px 14px; background: rgba(20, 28, 32, .98); border-bottom: 1px solid rgba(255,255,255,.08); flex: none; }
.ce-head { display: flex; align-items: center; gap: 7px; min-width: 0; }
.ce-head b { font-size: 14px; color: #F2F7F4; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; max-width: 28vw; }
.ce-chip { font-size: 11px; padding: 2px 8px; border-radius: 999px; background: rgba(255,255,255,.12); color: #D8E4DF; white-space: nowrap; }
.ce-chip.ghost { background: transparent; border: 1px solid rgba(255,255,255,.18); }
.ce-save { font-size: 11px; color: #8FA5BF; white-space: nowrap; }
.ce-save.dirty { color: #FCD34D; }
.ce-save.saving { color: #93C5FD; }
.ce-save.saved { color: #86EFAC; }
.ce-save.error { color: #FCA5A5; }
.ce-actions { display: flex; gap: 6px; flex: none; flex-wrap: wrap; justify-content: flex-end; }
.ce-btn { height: 29px; padding: 0 10px; border-radius: 7px; border: 1px solid rgba(255,255,255,.18); background: rgba(255,255,255,.08); color: #E8EFEC; font-size: 11.5px; cursor: pointer; white-space: nowrap; font-family: inherit; }
.ce-btn:hover:not(:disabled) { background: rgba(255,255,255,.16); }
.ce-btn:disabled { opacity: .42; cursor: not-allowed; }
.ce-btn.primary { background: #2C6E5A; border-color: #2C6E5A; color: #fff; }
.ce-btn.primary:hover:not(:disabled) { background: #35846C; }
.ce-btn.ghost { background: transparent; }
.ce-btn.danger { color: #FCA5A5; border-color: rgba(248,113,113,.35); }
.ce-btn.small { height: 25px; padding: 0 8px; font-size: 11px; }
.ce-btn.icon { width: 30px; padding: 0; font-size: 15px; }
.ce-btn.on { background: rgba(44,110,90,.55); border-color: #5EEAD4; color: #fff; }
.ce-conflict { display: flex; align-items: center; gap: 10px; padding: 7px 14px; background: rgba(180, 83, 9, .28); border-bottom: 1px solid rgba(251, 191, 36, .4); color: #FDE68A; font-size: 12px; flex: none; }
.ce-conflict span { flex: 1; }
.ce-loading { flex: 1; display: grid; place-items: center; color: #9DB0A8; font-size: 13px; }
.ce-body { flex: 1; min-height: 0; display: grid; grid-template-columns: 172px minmax(0, 1fr) 336px; }
.ce-pages { border-right: 1px solid rgba(255,255,255,.08); background: #131D21; display: flex; flex-direction: column; min-height: 0; }
.ce-panel-head { display: flex; align-items: center; justify-content: space-between; padding: 9px 11px; font-size: 11px; color: #9DB0A8; }
.ce-panel-head b { color: #E8EFEC; font-size: 12px; }
.ce-page-list { flex: 1; overflow-y: auto; padding: 0 9px 8px; display: flex; flex-direction: column; gap: 7px; }
.ce-page-item { position: relative; border-radius: 7px; overflow: hidden; border: 2px solid transparent; background: #1B272C; cursor: pointer; line-height: 0; flex: none; }
.ce-page-item.on { border-color: #5EEAD4; }
.ce-page-item.dragging { opacity: .45; }
.ce-thumb { width: 100%; aspect-ratio: 16 / 10; overflow: hidden; pointer-events: none; background: #0B1114; }
.ce-thumb :deep(.sc-page) { width: 100%; height: 100%; aspect-ratio: auto !important; }
.ce-page-no { position: absolute; left: 4px; top: 4px; background: rgba(8,12,14,.75); color: #fff; font-size: 10px; padding: 1px 5px; border-radius: 4px; line-height: 1.4; }
.ce-quiz-tag { position: absolute; right: 4px; top: 4px; background: rgba(37,99,235,.92); color: #fff; font-size: 9px; padding: 1px 4px; border-radius: 4px; line-height: 1.4; }
.ce-cmt-tag { position: absolute; left: 4px; bottom: 4px; background: rgba(217,119,6,.94); color: #fff; font-size: 9px; padding: 1px 4px; border-radius: 4px; line-height: 1.4; }
.ce-add-actions { padding: 9px; border-top: 1px solid rgba(255,255,255,.08); display: flex; flex-direction: column; gap: 5px; }
.ce-center { min-width: 0; min-height: 0; display: flex; flex-direction: column; padding: 8px 10px 6px; }
.ce-toolbar { display: flex; align-items: center; gap: 4px; flex-wrap: wrap; margin-bottom: 6px; min-height: 28px; }
.ce-divider { width: 1px; height: 18px; background: rgba(255,255,255,.14); margin: 0 2px; }
.ce-spacer { flex: 1; }
.ce-menu-wrap { position: relative; }
.ce-menu { position: absolute; top: 30px; left: 0; z-index: 60; min-width: 132px; max-height: 320px; overflow-y: auto; background: #1B2A2F; border: 1px solid rgba(255,255,255,.16); border-radius: 9px; padding: 5px; box-shadow: 0 12px 32px rgba(0,0,0,.45); display: flex; flex-direction: column; gap: 2px; }
.ce-menu.wide { min-width: 220px; }
.ce-menu-item { border: none; background: transparent; color: #DCE9F8; text-align: left; font-size: 11.5px; padding: 6px 8px; border-radius: 6px; cursor: pointer; display: flex; flex-direction: column; gap: 2px; font-family: inherit; }
.ce-menu-item:hover:not(:disabled) { background: rgba(94,234,212,.14); color: #fff; }
.ce-menu-item em { font-style: normal; font-size: 10px; color: #8FA5BF; }
.ce-menu-item:disabled { opacity: .4; cursor: not-allowed; }
.ce-stage { flex: 1; min-height: 0; display: flex; align-items: center; justify-content: center; background: #0B1114; border-radius: 10px; padding: 10px; overflow: hidden; position: relative; }
.ce-empty { color: #9DB0A8; font-size: 13px; }
.ce-page-frame { position: relative; flex: none; overflow: visible; user-select: none; line-height: 0; box-shadow: 0 12px 40px rgba(0,0,0,.45); }
.ce-page-frame :deep(.sc-page) { border-radius: 2px; }
.ce-sel-layer { position: absolute; inset: 0; pointer-events: none; }
.ce-sel-box { position: absolute; border: 1.5px solid #5EEAD4; box-sizing: border-box; cursor: move; pointer-events: auto; transform-origin: center center; box-shadow: 0 0 0 1px rgba(94,234,212,.18); }
.ce-sel-box.locked { border-style: dashed; border-color: #FBBF24; cursor: default; }
.ce-sel-tag { position: absolute; left: 0; top: -17px; background: #0F766E; color: #fff; font-size: 9.5px; line-height: 1.4; padding: 1px 4px; border-radius: 3px; white-space: nowrap; pointer-events: none; }
.ce-handle { position: absolute; width: 9px; height: 9px; background: #fff; border: 1.5px solid #0F766E; border-radius: 2px; pointer-events: auto; touch-action: none; }
.ce-handle.h-nw { left: -5px; top: -5px; cursor: nwse-resize; }
.ce-handle.h-n { left: calc(50% - 4.5px); top: -5px; cursor: ns-resize; }
.ce-handle.h-ne { right: -5px; top: -5px; cursor: nesw-resize; }
.ce-handle.h-e { right: -5px; top: calc(50% - 4.5px); cursor: ew-resize; }
.ce-handle.h-se { right: -5px; bottom: -5px; cursor: nwse-resize; }
.ce-handle.h-s { left: calc(50% - 4.5px); bottom: -5px; cursor: ns-resize; }
.ce-handle.h-sw { left: -5px; bottom: -5px; cursor: nesw-resize; }
.ce-handle.h-w { left: -5px; top: calc(50% - 4.5px); cursor: ew-resize; }
.ce-rotate-stem { position: absolute; left: 50%; top: -22px; width: 1px; height: 22px; background: #5EEAD4; pointer-events: none; }
.ce-rotate-handle { position: absolute; left: calc(50% - 6px); top: -32px; width: 12px; height: 12px; border-radius: 50%; background: #5EEAD4; border: 2px solid #0F172A; cursor: grab; pointer-events: auto; touch-action: none; }
.ce-marquee { position: absolute; border: 1px dashed #5EEAD4; background: rgba(94,234,212,.12); pointer-events: none; }
.ce-guide { position: absolute; background: #F472B6; pointer-events: none; z-index: 5; }
.ce-tip { margin-top: 6px; font-size: 10.5px; color: #7E968B; line-height: 1.5; flex: none; }
.ce-right { border-left: 1px solid rgba(255,255,255,.08); background: #16211F; display: flex; flex-direction: column; min-height: 0; }
.ce-tabs { display: flex; border-bottom: 1px solid rgba(255,255,255,.08); flex: none; }
.ce-tabs button { flex: 1; height: 36px; border: none; background: transparent; color: #9DB0A8; font-size: 11.5px; cursor: pointer; border-bottom: 2px solid transparent; padding: 0; font-family: inherit; }
.ce-tabs button.on { color: #5EEAD4; border-bottom-color: #5EEAD4; }
.ce-panel-body { flex: 1; overflow-y: auto; padding: 11px; display: flex; flex-direction: column; gap: 6px; }
.ce-panel-tip { font-size: 11px; color: #8FA5BF; line-height: 1.6; }
.ce-prop-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 2px; }
.ce-prop-head b { font-size: 12.5px; color: #fff; }
.ce-type-chip { font-size: 10px; color: #5EEAD4; border: 1px solid rgba(94,234,212,.35); padding: 1px 6px; border-radius: 999px; }
.ce-label { font-size: 11px; color: #B6C7DC; display: flex; justify-content: space-between; align-items: center; margin-top: 3px; }
.ce-label em { font-style: normal; color: #5EEAD4; }
.ce-input { width: 100%; border-radius: 7px; border: 1px solid rgba(255,255,255,.16); background: rgba(255,255,255,.06); color: #E8EFEC; padding: 6px 8px; font-size: 11.5px; line-height: 1.5; resize: vertical; box-sizing: border-box; outline: none; font-family: inherit; }
.ce-input:focus { border-color: #5EEAD4; }
select.ce-input { height: 29px; padding: 2px 6px; }
input[type="range"] { width: 100%; accent-color: #2C6E5A; height: 16px; }
.ce-color { width: 34px; height: 25px; border: 1px solid rgba(255,255,255,.2); border-radius: 5px; background: transparent; padding: 1px; cursor: pointer; }
.row.gap-sm { display: flex; align-items: center; gap: 6px; }
.row.gap-sm.wrap { flex-wrap: wrap; }
.ce-grid2 { display: grid; grid-template-columns: 1fr 1fr; gap: 7px; }
.ce-grid4 { display: grid; grid-template-columns: repeat(4, 1fr); gap: 5px; }
.ce-mini { font-size: 10px; color: #8FA5BF; display: flex; flex-direction: column; gap: 2px; }
.ce-mini input { width: 100%; height: 25px; border-radius: 5px; border: 1px solid rgba(255,255,255,.14); background: rgba(255,255,255,.06); color: #E8EFEC; padding: 0 4px; font-size: 11px; box-sizing: border-box; }
.ce-seg { display: flex; border: 1px solid rgba(255,255,255,.14); border-radius: 7px; overflow: hidden; }
.ce-seg button { flex: 1; height: 26px; border: none; background: transparent; color: #9DB0A8; font-size: 11px; cursor: pointer; font-family: inherit; }
.ce-seg button.on { background: rgba(44,110,90,.55); color: #fff; }
.ce-presets { display: flex; flex-wrap: wrap; gap: 5px; }
.ce-preset { display: inline-flex; align-items: center; gap: 4px; border: 1px solid rgba(255,255,255,.14); background: rgba(255,255,255,.05); color: #D8E4DF; border-radius: 6px; padding: 2px 6px; font-size: 10px; cursor: pointer; font-family: inherit; }
.ce-preset span { display: inline-grid; place-items: center; width: 16px; height: 16px; border-radius: 3px; font-size: 8px; font-weight: 700; }
.ce-preset.on { border-color: #5EEAD4; background: rgba(44,110,90,.28); }
.ce-section-title { margin-top: 10px; padding-top: 9px; border-top: 1px solid rgba(255,255,255,.09); font-size: 11.5px; color: #DCE9F8; font-weight: 700; }
.ce-img-preview { width: 100%; height: 110px; border-radius: 8px; background: #0B1114; border: 1px solid rgba(255,255,255,.1); display: grid; place-items: center; overflow: hidden; color: #7E968B; font-size: 11px; }
.ce-img-preview img { max-width: 100%; max-height: 100%; object-fit: contain; }
.ce-quiz-opt-row { display: flex; align-items: center; gap: 5px; }
.ce-quiz-opt-row .ce-input { flex: 1; }
.ce-opt-radio { width: 24px; height: 24px; flex: none; border-radius: 50%; border: 1px solid rgba(255,255,255,.22); background: rgba(255,255,255,.06); color: #B6C7DC; font-size: 10px; cursor: pointer; font-weight: 700; }
.ce-opt-radio.on { background: #16A34A; border-color: #16A34A; color: #fff; }
.ce-empty-side { color: #8FA5BF; font-size: 11.5px; line-height: 1.7; padding: 8px 2px; }
.ce-empty-side p { margin: 0 0 8px; }
.ce-layer-item { display: flex; align-items: center; gap: 5px; padding: 6px 6px; border: 1px solid rgba(255,255,255,.09); background: rgba(255,255,255,.03); border-radius: 7px; cursor: pointer; }
.ce-layer-item.on { border-color: #5EEAD4; background: rgba(44,110,90,.24); }
.ce-layer-type { width: 18px; height: 18px; flex: none; display: grid; place-items: center; border-radius: 4px; background: rgba(255,255,255,.1); color: #9FF3DF; font-size: 10px; font-weight: 700; }
.ce-layer-name { flex: 1; min-width: 0; font-size: 11px; color: #E8EFEC; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.ce-layer-name em { font-style: normal; color: #8FA5BF; }
.ce-layer-btn { flex: none; width: 20px; height: 20px; padding: 0; border: none; border-radius: 4px; background: rgba(255,255,255,.07); color: #B6C7DC; font-size: 9.5px; cursor: pointer; }
.ce-layer-btn:hover { background: rgba(255,255,255,.16); color: #fff; }
.ce-theme-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 6px; }
.ce-theme-card { display: flex; flex-direction: column; align-items: center; gap: 4px; padding: 6px 4px; border-radius: 8px; border: 1px solid rgba(255,255,255,.12); background: rgba(255,255,255,.04); color: #D8E4DF; font-size: 10.5px; cursor: pointer; font-family: inherit; }
.ce-theme-card.on { border-color: #5EEAD4; background: rgba(44,110,90,.25); color: #fff; }
.ce-theme-swatch { width: 100%; height: 26px; border-radius: 5px; position: relative; overflow: hidden; display: block; }
.ce-theme-swatch i { position: absolute; left: 4px; top: 4px; width: 5px; height: 18px; border-radius: 2px; }
.ce-asset-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 7px; margin-top: 4px; }
.ce-asset-item { position: relative; border: 1px solid rgba(255,255,255,.1); background: rgba(255,255,255,.04); border-radius: 8px; overflow: hidden; cursor: pointer; padding-bottom: 4px; }
.ce-asset-item:hover { border-color: #5EEAD4; }
.ce-asset-thumb { height: 62px; background: #0B1114; display: grid; place-items: center; color: #5EEAD4; font-size: 22px; overflow: hidden; }
.ce-asset-thumb img { width: 100%; height: 100%; object-fit: cover; display: block; }
.ce-asset-name { padding: 3px 5px 0; font-size: 10px; color: #D8E4DF; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.ce-asset-del { position: absolute; right: 3px; top: 3px; width: 18px; height: 18px; border-radius: 50%; border: none; background: rgba(8,12,14,.75); color: #FCA5A5; font-size: 12px; cursor: pointer; line-height: 1; }
.ce-comment-box { display: flex; flex-direction: column; gap: 5px; background: rgba(255,255,255,.03); border: 1px solid rgba(255,255,255,.08); border-radius: 8px; padding: 7px; }
.ce-check { display: inline-flex; align-items: center; gap: 4px; font-size: 11px; color: #B6C7DC; cursor: pointer; }
.ce-mention-chips { display: flex; flex-wrap: wrap; gap: 4px; }
.ce-mention-chip { display: inline-flex; align-items: center; gap: 3px; background: rgba(44,110,90,.45); color: #9FF3DF; border-radius: 999px; padding: 1px 6px; font-size: 10.5px; }
.ce-mention-chip button { border: none; background: transparent; color: #9FF3DF; cursor: pointer; padding: 0; font-size: 11px; }
.ce-mention-pop { position: absolute; left: 0; bottom: 30px; z-index: 50; width: 200px; max-height: 220px; overflow-y: auto; background: #1B2A2F; border: 1px solid rgba(255,255,255,.16); border-radius: 8px; box-shadow: 0 12px 28px rgba(0,0,0,.45); padding: 4px; display: flex; flex-direction: column; gap: 2px; }
.ce-mention-item { display: flex; justify-content: space-between; gap: 6px; border: none; background: transparent; color: #DCE9F8; padding: 5px 7px; border-radius: 5px; font-size: 11px; cursor: pointer; text-align: left; font-family: inherit; }
.ce-mention-item:hover { background: rgba(94,234,212,.14); }
.ce-mention-item span { color: #8FA5BF; font-size: 10px; }
.ce-comment-item { border: 1px solid rgba(255,255,255,.09); background: rgba(255,255,255,.03); border-radius: 8px; padding: 7px 8px; display: flex; flex-direction: column; gap: 4px; }
.ce-comment-item.resolved { opacity: .62; }
.ce-comment-head { display: flex; align-items: center; gap: 5px; flex-wrap: wrap; }
.ce-comment-head b { font-size: 11.5px; color: #fff; }
.ce-comment-page { font-size: 10px; color: #5EEAD4; border: 1px solid rgba(94,234,212,.3); border-radius: 999px; padding: 0 5px; cursor: pointer; }
.ce-resolved-tag { font-size: 10px; color: #86EFAC; border: 1px solid rgba(134,239,172,.35); border-radius: 999px; padding: 0 5px; }
.ce-comment-content { font-size: 11.5px; color: #DCE9F8; line-height: 1.6; white-space: pre-wrap; word-break: break-word; }
.ce-comment-mentions { display: flex; flex-wrap: wrap; gap: 4px; font-size: 10.5px; color: #9FF3DF; }
.ce-ai-block { border: 1px solid rgba(255,255,255,.09); background: rgba(255,255,255,.03); border-radius: 9px; padding: 8px; display: flex; flex-direction: column; gap: 6px; }
.ce-ai-title { font-size: 12px; color: #fff; }
.ce-ai-tip { font-size: 10.5px; color: #8FA5BF; line-height: 1.6; }
.ce-ai-summary { font-size: 11.5px; color: #DCE9F8; line-height: 1.6; margin: 2px 0; background: rgba(255,255,255,.05); padding: 7px 8px; border-radius: 7px; }
.ce-ai-card { border: 1px solid rgba(255,255,255,.1); border-radius: 9px; padding: 8px; display: flex; flex-direction: column; gap: 5px; background: rgba(255,255,255,.03); }
.ce-ai-card-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.ce-ai-card-head b { font-size: 12px; color: #fff; }
.ce-ai-focus { font-size: 10px; color: #5EEAD4; border: 1px solid rgba(94,234,212,.4); padding: 1px 6px; border-radius: 999px; white-space: nowrap; }
.ce-ai-reason { margin: 0; font-size: 11px; color: #B6C7DC; line-height: 1.55; }
.ce-ai-items { margin: 0; padding-left: 15px; font-size: 11px; color: #D8E4DF; line-height: 1.6; }
.ce-ai-basis { display: flex; flex-direction: column; gap: 2px; padding: 5px 7px; border-radius: 6px; background: rgba(94,234,212,.07); border: 1px dashed rgba(94,234,212,.28); }
.ce-ai-basis b { font-size: 10px; color: #5EEAD4; font-weight: 600; }
.ce-ai-basis span { font-size: 10px; color: #A8C0D8; line-height: 1.5; }
.ce-ai-changes { display: flex; flex-direction: column; gap: 3px; }
.ce-ai-change { display: flex; gap: 5px; align-items: flex-start; font-size: 10.5px; color: #B6C7DC; line-height: 1.5; }
.ce-ai-type { flex: none; font-size: 9.5px; padding: 1px 4px; border-radius: 4px; background: rgba(44,110,90,.4); color: #9FF3DF; }
.ce-loading-inline { display: flex; align-items: center; gap: 8px; font-size: 11.5px; color: #B6C7DC; padding: 6px 0; }
.ce-source { font-size: 10px; padding: 2px 6px; border-radius: 999px; background: rgba(44,110,90,.35); color: #5EEAD4; align-self: flex-start; }
.ce-meta-line { margin-top: 6px; font-size: 10.5px; color: #7E968B; line-height: 1.6; display: flex; flex-direction: column; gap: 2px; }
.ce-diff-summary { font-size: 11px; color: #DCE9F8; line-height: 1.65; background: rgba(255,255,255,.05); border-radius: 7px; padding: 7px 8px; }
.ce-diff-row { display: flex; align-items: center; gap: 5px; flex-wrap: wrap; padding: 5px 6px; border-radius: 6px; background: rgba(255,255,255,.035); cursor: pointer; font-size: 10.5px; color: #B6C7DC; }
.ce-diff-row:hover { background: rgba(94,234,212,.1); }
.ce-diff-row b { color: #fff; font-size: 11px; }
.ce-diff-tag { font-size: 9.5px; border-radius: 999px; padding: 0 5px; }
.ce-diff-tag.changed { background: rgba(217,119,6,.3); color: #FCD34D; }
.ce-diff-tag.added { background: rgba(22,163,74,.3); color: #86EFAC; }
.ce-diff-tag.removed { background: rgba(220,38,38,.3); color: #FCA5A5; }
.ce-diff-change { flex-basis: 100%; color: #8FA5BF; line-height: 1.5; }
.ce-modal-mask { position: fixed; inset: 0; z-index: 360; background: rgba(8,12,14,.78); display: grid; place-items: center; padding: 20px; }
.ce-modal { width: min(560px, 94vw); max-height: 88vh; overflow-y: auto; background: #16211F; border: 1px solid rgba(255,255,255,.12); border-radius: 14px; padding: 14px; display: flex; flex-direction: column; gap: 10px; box-shadow: 0 22px 60px rgba(0,0,0,.5); }
.ce-modal.wide { width: min(900px, 95vw); }
.ce-modal-head { display: flex; align-items: center; gap: 8px; }
.ce-modal-head b { font-size: 14px; }
.ce-theme-row { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.ce-theme-pill { display: inline-flex; align-items: center; gap: 4px; height: 25px; padding: 0 8px; border-radius: 999px; border: 1px solid rgba(255,255,255,.14); background: rgba(255,255,255,.05); color: #D8E4DF; font-size: 11px; cursor: pointer; font-family: inherit; }
.ce-theme-pill i { width: 8px; height: 8px; border-radius: 50%; display: inline-block; }
.ce-theme-pill.on { border-color: #5EEAD4; background: rgba(44,110,90,.32); color: #fff; }
.ce-tpl-grid { display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px; }
.ce-tpl-card { display: flex; flex-direction: column; gap: 3px; text-align: left; border: 1px solid rgba(255,255,255,.12); background: rgba(255,255,255,.04); border-radius: 9px; padding: 6px; color: #DCE9F8; cursor: pointer; font-family: inherit; }
.ce-tpl-card:hover { border-color: #5EEAD4; background: rgba(44,110,90,.2); }
.ce-tpl-preview { width: 100%; aspect-ratio: 16 / 9; overflow: hidden; border-radius: 5px; background: #0B1114; margin-bottom: 3px; pointer-events: none; }
.ce-tpl-preview :deep(.sc-page) { width: 100%; height: 100%; aspect-ratio: auto !important; }
.ce-tpl-card b { font-size: 12px; color: #fff; }
.ce-tpl-card span { font-size: 10px; color: #8FA5BF; }
.ce-preview { position: fixed; inset: 0; z-index: 380; background: rgba(8,12,14,.97); display: flex; flex-direction: column; }
.ce-preview-bar { display: flex; align-items: center; gap: 8px; padding: 10px 16px; border-bottom: 1px solid rgba(255,255,255,.1); }
.ce-preview-bar b { font-size: 14px; color: #fff; }
.ce-preview-stage { flex: 1; display: grid; place-items: center; padding: 16px; overflow: hidden; }
.ce-preview-frame { box-shadow: 0 18px 60px rgba(0,0,0,.6); }
.ce-preview-tip { text-align: center; padding: 8px; font-size: 11px; color: #7E968B; }
.fullscreen { background: #0B1114; }
@media (max-width: 1180px) {
  .ce-body { grid-template-columns: 140px minmax(0, 1fr) 300px; }
  .ce-actions .ce-btn { padding: 0 7px; font-size: 11px; }
  .ce-tpl-grid { grid-template-columns: repeat(2, 1fr); }
}
</style>
