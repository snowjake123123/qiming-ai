<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">内容工厂</div>
        <div class="page-sub">口播脚本一次生成，照片一键生成克隆人口播视频</div>
      </div>
      <div class="page-actions">
        <span class="tag tag-plain">已发布 {{ published }} 条</span>
        <span class="tag tag-amber">队列 {{ queue.length }} 条</span>
      </div>
    </div>

    <div class="split">
      <div class="stack">
        <div class="card">
          <div class="card-title">生成一条内容</div>
          <div class="chip-tabs" style="margin-top: 10px">
            <button :class="{ on: mode === 'CONTENT' }" @click="mode = 'CONTENT'">营销内容</button>
            <button :class="{ on: mode === 'NOTICE' }" @click="mode = 'NOTICE'">通知公告</button>
            <button :class="{ on: mode === 'CLONE' }" @click="mode = 'CLONE'">克隆人视频</button>
          </div>
          <template v-if="mode === 'CONTENT'">
          <div class="field-row" style="margin-top: 12px">
            <div class="field" style="flex: 2">
              <label>选题</label>
              <input v-model="topic" class="input" placeholder="例如：孩子背单词总记不住怎么办" maxlength="80" />
            </div>
            <div class="field">
              <label>平台</label>
              <select v-model="platform" class="select">
                <option>抖音</option><option>视频号</option><option>小红书</option><option>朋友圈</option>
              </select>
            </div>
            <div class="field">
              <label>形式</label>
              <select v-model="contentType" class="select">
                <option value="VIDEO">口播视频</option><option value="ARTICLE">图文</option><option value="SCRIPT">朋友圈文案</option>
              </select>
            </div>
          </div>
          <button class="btn btn-primary" style="margin-top: 12px" :disabled="!topic.trim() || loading" @click="generate">
            <Icon name="spark" :size="14" /> {{ loading ? '生成中…' : '生成脚本' }}
          </button>

          <div v-if="draftTitle || loading" style="margin-top: 16px">
            <div class="field" v-if="draftTitle">
              <label>标题</label>
              <input v-model="draftTitle" class="input" maxlength="80" />
            </div>
            <div class="field" style="margin-top: 10px" v-if="draftScript">
              <label>脚本（可修改）</label>
              <textarea v-model="draftScript" class="textarea" rows="10"></textarea>
            </div>
            <div class="row" style="margin-top: 10px" v-if="draftScript">
              <span class="tag" :class="source === 'MODEL' ? 'tag-jade' : 'tag-plain'">{{ source === 'MODEL' ? '模型生成' : '基础文案' }}</span>
              <span class="spacer"></span>
              <button class="btn btn-sm" @click="reset">清空</button>
              <button class="btn btn-sm btn-pine" @click="save">加入队列</button>
            </div>
          </div>
          </template>

          <div v-if="mode === 'NOTICE'">
            <div class="field" style="margin-top: 12px">
              <label>公告要点</label>
              <textarea v-model="noticeTopic" class="textarea" rows="3"
                        placeholder="例如：下周一因校区消防演练，18:30 后的课程调整到 19:00，请家长提前 10 分钟接送。"></textarea>
            </div>
            <div class="field-row" style="margin-top: 10px">
              <div class="field">
                <label>推送对象</label>
                <select v-model="noticeAudience" class="select">
                  <option>全体家长</option><option>在读学员家长</option>
                  <option>试听家长</option><option>某个班级家长</option>
                </select>
              </div>
              <div class="field">
                <label>语气</label>
                <select v-model="noticeTone" class="select">
                  <option value="formal">正式通知</option><option value="warm">亲切口语</option>
                </select>
              </div>
            </div>
            <button class="btn btn-primary" style="margin-top: 12px"
                    :disabled="!noticeTopic.trim() || noticeLoading" @click="generateNotice">
              <Icon name="spark" :size="14" /> {{ noticeLoading ? '生成中…' : '生成三版公告' }}
            </button>

            <div v-if="notice.title || noticeLoading" class="stack" style="margin-top: 14px">
              <div v-if="noticeLoading" class="loading-inline"><span class="dot-pulse"></span>正在生成正式版、群版与朋友圈版…</div>
              <template v-else>
                <div class="field"><label>标题（可改）</label><input v-model="notice.title" class="input" maxlength="80" /></div>
                <div class="field"><label>正式版公告</label><textarea v-model="notice.body" class="textarea" rows="7"></textarea></div>
                <div class="field"><label>家长群短版</label><textarea v-model="notice.shortBody" class="textarea" rows="3"></textarea></div>
                <div class="field"><label>朋友圈文案</label><textarea v-model="notice.momentText" class="textarea" rows="3"></textarea></div>
                <div class="row">
                  <span class="tag" :class="notice.source === 'MODEL' ? 'tag-jade' : 'tag-plain'">
                    {{ notice.source === 'MODEL' ? '模型生成' : '基础文案' }}
                  </span>
                  <span class="spacer"></span>
                  <button class="btn btn-sm" @click="copyNotice('body')">复制正式版</button>
                  <button class="btn btn-sm" @click="copyNotice('shortBody')">复制群版</button>
                  <button class="btn btn-sm" @click="copyNotice('momentText')">复制朋友圈</button>
                </div>
              </template>
            </div>
          </div>

          <div v-if="mode === 'CLONE'" class="clone-panel">
            <div class="clone-templates">
              <button v-for="t in cloneTemplates" :key="t.code" type="button" class="tpl-card"
                      :class="{ on: cloneTemplateCode === t.code }" @click="selectTemplate(t.code)">
                <div class="tpl-thumb" :style="{ background: `linear-gradient(160deg, ${t.fromColor}, ${t.toColor})` }">
                  <template v-if="t.sample">
                    <video :src="exampleVideo" :poster="examplePoster" muted loop autoplay playsinline></video>
                    <span class="tpl-chip">示例片</span>
                  </template>
                  <template v-else-if="clonePhotoUrl">
                    <img :src="api.fileUrl(clonePhotoUrl)" alt="" />
                    <i class="tpl-tint" :style="{ background: `linear-gradient(165deg, ${t.fromColor}55, transparent 45%, ${t.toColor}88)` }"></i>
                  </template>
                  <template v-else>
                    <i class="tpl-glow" :style="{ background: t.accentColor }"></i>
                    <i class="tpl-ring" :style="{ borderColor: t.accentColor }"></i>
                  </template>
                  <span class="tpl-accent" :style="{ background: t.accentColor }"></span>
                </div>
                <b>{{ t.name }}</b>
                <span>{{ t.tag }}</span>
              </button>
            </div>

            <div v-if="cloneEngines.length" class="engine-tabs">
              <button v-for="e in cloneEngines" :key="e.code" type="button" class="engine-tab"
                      :class="{ on: cloneEngine === e.code }" :disabled="!e.available || cloneWorking || cloneSubmitting"
                      :title="e.denyReason || ''" @click="cloneEngine = e.code">
                <div class="engine-tab-head">
                  <b>{{ e.name }}</b>
                  <span class="engine-eta">
                    {{ !e.technicalAvailable ? '未配置' : (!e.allowed ? '未开通' : `${e.unitPrice} 积分/${e.unitName}`) }}
                  </span>
                </div>
                <span class="engine-desc">{{ e.denyReason || e.desc }}</span>
              </button>
            </div>

            <div class="clone-editor">
              <div class="clone-stage-wrap">
                <div class="clone-stage" :style="stageStyle">
                  <template v-if="clonePhotoUrl">
                    <img :src="api.fileUrl(clonePhotoUrl)" alt="克隆人照片预览" class="stage-photo" />
                  </template>
                  <template v-else-if="selectedTemplate && selectedTemplate.sample">
                    <video :src="exampleVideo" :poster="examplePoster" muted loop autoplay playsinline class="stage-photo"></video>
                  </template>
                  <div v-else class="stage-empty">
                    <span>拍照或上传一张<br />正脸照片开始预览</span>
                  </div>
                  <div class="stage-tint" :style="stageTintStyle"></div>
                  <div class="stage-top">
                    <span class="stage-badge" :style="{ borderColor: stageAccent, color: stageText }">
                      <i :style="{ background: stageAccent }"></i>{{ selectedTemplate?.badge || '启明AI · 每日口播' }}
                    </span>
                  </div>
                  <div class="stage-bottom">
                    <div class="stage-name" :style="{ borderColor: stageAccent }">
                      <b :style="{ color: stageText }">{{ clonePresenter || selectedTemplate?.defaultPresenter || '启明AI' }}</b>
                      <span :style="{ color: stageAccent }">启明AI · 数字人口播</span>
                    </div>
                    <div class="stage-caption">{{ cloneCaptionPreview || '口播字幕会显示在这里' }}</div>
                    <div class="stage-mark" :style="{ color: stageText }">● 启明AI · 数字人</div>
                  </div>
                  <div v-if="cloneWorking" class="stage-progress">
                    <span class="dot-pulse"></span>
                    <b>{{ cloneActiveTask?.engine === 'omni' ? '口型同步生成中' : '正在生成视频' }}</b>
                    <span v-if="cloneActiveTask?.engine === 'omni'">合成真实口型与表情，约 3~8 分钟</span>
                    <span v-else>合成语音、字幕与画面…</span>
                    <em v-if="cloneElapsed" class="stage-elapsed">已等待 {{ cloneElapsed }}</em>
                  </div>
                </div>
                <div class="clone-photo-actions">
                  <button type="button" class="btn btn-sm" :disabled="cloneUploading" @click="pickPhoto('camera')">
                    {{ clonePhotoUrl ? '重新拍照' : '拍照' }}
                  </button>
                  <button type="button" class="btn btn-sm" :disabled="cloneUploading" @click="pickPhoto('album')">
                    {{ cloneUploading ? '上传中…' : (clonePhotoUrl ? '更换照片' : '上传照片') }}
                  </button>
                </div>
                <div class="small muted" style="text-align: center">上传后自动检测照片质量，并按正脸、清晰、光线、背景给出建议</div>
                <input ref="cameraInput" type="file" accept="image/*" capture="user" style="display: none" @change="onClonePhotoPicked" />
                <input ref="albumInput" type="file" accept="image/*" style="display: none" @change="onClonePhotoPicked" />
              </div>

              <div class="clone-form">
                <div v-if="clonePhotoChecking" class="clone-quality checking">正在检测照片质量…</div>
                <div v-else-if="clonePhotoQuality" class="clone-quality" :class="clonePhotoQuality.level.toLowerCase()">
                  <div class="row">
                    <b>照片检测：{{ cloneQualityLabel(clonePhotoQuality.level) }}</b>
                    <span class="tag" :class="cloneQualityTag(clonePhotoQuality.level)">{{ clonePhotoQuality.score }} 分</span>
                    <span class="spacer"></span>
                    <span class="small muted">{{ clonePhotoQuality.width }}×{{ clonePhotoQuality.height }}</span>
                  </div>
                  <div v-if="clonePhotoQuality.issues?.length" class="clone-quality-list">
                    <div v-for="it in clonePhotoQuality.issues" :key="it.code"
                         class="clone-quality-item" :class="{ blocking: it.blocking }">
                      <b>{{ it.blocking ? '需要重拍' : '优化建议' }} · {{ it.label }}</b>
                      <span>{{ it.advice }}</span>
                    </div>
                  </div>
                  <div class="small muted">{{ clonePhotoQuality.summary }}</div>
                </div>
                <div v-if="cloneMeta.shootingTips?.length && (!clonePhotoQuality || clonePhotoQuality.level !== 'PASS')" class="clone-tips">
                  <span v-for="tip in cloneMeta.shootingTips" :key="tip.title">
                    <b>{{ tip.title }}：</b>{{ tip.desc }}
                  </span>
                </div>

                <div class="field-row">
                  <div class="field">
                    <label>称呼 / 署名</label>
                    <input v-model="clonePresenter" class="input" maxlength="16" placeholder="例如：王老师" />
                  </div>
                  <div class="field">
                    <label>视频标题（可选）</label>
                    <input v-model="cloneTitle" class="input" maxlength="60" :placeholder="selectedTemplate?.defaultTitle || '例如：每日口播分享'" />
                  </div>
                </div>
                <div class="field" style="margin-top: 10px">
                  <label>配音音色</label>
                  <div class="voice-grid">
                    <button v-for="v in cloneVoices" :key="v.code" type="button" class="voice-chip"
                            :class="{ on: cloneVoiceCode === v.code }" :disabled="cloneWorking || cloneSubmitting"
                            @click="cloneVoiceCode = v.code">
                      <b>{{ v.name }}</b>
                      <span>{{ v.description }}</span>
                    </button>
                  </div>
                </div>
                <div class="field" style="margin-top: 10px">
                  <label>口播文案 <span class="muted">（{{ cloneScript.length }}/{{ cloneMeta.maxChars || 150 }} 字左右，最多 150 字）</span></label>
                  <textarea v-model="cloneScript" class="textarea" rows="5" maxlength="150"
                            placeholder="输入想让数字人念出来的口播文案，6~150 个字；预计时长超过单条上限会提示缩短"
                            @input="cloneScriptAuto = false"></textarea>
                </div>
                <div v-if="selectedTemplate" class="small muted" style="margin-top: 8px">
                  <b>{{ selectedTemplate.name }}</b>：{{ selectedTemplate.description }}
                </div>
                <div class="clone-estimate" :class="{ bad: cloneEstimate && (!cloneEstimate.valid || !cloneEstimate.allowed || !cloneEstimate.enough) }">
                  <template v-if="cloneEstimateLoading">正在计算预计时长与扣费…</template>
                  <template v-else-if="cloneEstimate">
                    <div v-if="cloneEstimate.valid" class="row">
                      <span>预计时长 <b>{{ cloneEstimate.estimatedSeconds }} 秒</b></span>
                      <span>预计扣费 <b>{{ cloneEstimate.estimatedCredits }} 积分</b></span>
                      <span class="spacer"></span>
                      <span class="small muted">{{ cloneEstimate.unitPrice }} 积分/{{ cloneEstimate.unitName }} · 机构余 {{ cloneEstimate.remainingCredits }} 积分</span>
                    </div>
                    <div v-if="!cloneEstimate.allowed" class="clone-estimate-msg">{{ cloneEstimate.denyReason || '当前岗位暂未开通该生成方式' }}</div>
                    <div v-else-if="!cloneEstimate.valid || cloneEstimate.exceeded || !cloneEstimate.enough" class="clone-estimate-msg">{{ cloneEstimate.message || '暂不可生成' }}</div>
                    <div v-else class="small muted">按成片秒数扣 AI 积分，当前版本输出时长与预估一致</div>
                  </template>
                  <template v-else>填写文案后显示预计时长与扣费</template>
                </div>
                <button class="btn btn-primary" style="margin-top: 12px"
                        :disabled="!cloneCanGenerate"
                        @click="generateClone">
                  <Icon name="spark" :size="14" />
                  {{ cloneWorking ? '正在生成…' : (cloneSubmitting ? '提交中…' : '生成克隆人视频') }}
                </button>
                <div class="small muted" style="margin-top: 8px">
                  <template v-if="cloneEngine === 'omni'">
                    调用火山 OmniHuman 2.0 生成真实口型、表情与头部动作，再叠加模板字幕与包装；{{ cloneEngineInfo?.eta }}，生成期间可离开页面，完成后自动刷新结果。
                  </template>
                  <template v-else>
                    本地合成 9:16 竖屏口播视频：照片推镜、自动配音、字幕与模板包装，{{ cloneEngineInfo?.eta || '约 10 秒' }}，价格更低，可作为口型同步的低价替代。
                  </template>
                  单条最长 {{ cloneMeta.maxSeconds || 20 }} 秒，同一账号同时最多 {{ cloneMeta.maxConcurrentPerUser || 2 }} 个任务。
                </div>
              </div>
            </div>

            <div v-if="cloneActiveTask" ref="resultRef" class="clone-result-card">
              <template v-if="cloneWorking">
                <div class="row">
                  <span class="dot-pulse"></span>
                  <b class="small">{{ cloneActiveTask.engine === 'omni' ? '正在口型同步' : '正在生成' }}「{{ cloneActiveTask.title }}」</b>
                  <span v-if="cloneActiveTask.engine === 'omni'" class="small muted">
                    OmniHuman 2.0 正在合成真实口型与表情，{{ cloneElapsed ? '已等待 ' + cloneElapsed + '，' : '' }}约 3~8 分钟，可离开页面稍后回来查看…
                  </span>
                  <span v-else class="small muted">正在合成语音、字幕与画面，通常 10~30 秒完成，请稍候…</span>
                </div>
              </template>
              <template v-else-if="cloneActiveTask.status === 'DONE'">
                <div class="clone-result-grid">
                  <video class="clone-result-video" :src="api.fileUrl(cloneActiveTask.videoUrl)"
                         :poster="api.fileUrl(cloneActiveTask.coverUrl || cloneActiveTask.photoUrl)" controls playsinline></video>
                  <div class="clone-result-info">
                    <div class="row">
                      <span class="tag tag-jade">已完成</span>
                      <b>{{ cloneActiveTask.title }}</b>
                    </div>
                    <div class="small muted" style="margin-top: 6px">
                      {{ cloneActiveTask.templateName }} · {{ engineName(cloneActiveTask.engine) }} · {{ cloneActiveTask.voiceName || '女声 · 亲切' }} · {{ cloneActiveTask.presenterName }} · {{ cloneActiveTask.durationSeconds }} 秒
                    </div>
                    <div v-if="cloneActiveTask.estimatedCredits" class="small" style="margin-top: 4px">
                      预估 {{ cloneActiveTask.estimatedSeconds || cloneActiveTask.durationSeconds }} 秒 / {{ cloneActiveTask.estimatedCredits }} 积分
                      <template v-if="cloneActiveTask.actualCredits"> · 实扣 {{ cloneActiveTask.actualCredits }} 积分</template>
                    </div>
                    <p class="small muted" style="margin-top: 8px; white-space: pre-line">{{ cloneActiveTask.script }}</p>
                    <div class="row" style="margin-top: 10px">
                      <a class="btn btn-sm btn-primary" :href="api.fileUrl(cloneActiveTask.videoUrl)"
                         :download="downloadName(cloneActiveTask)">下载视频</a>
                      <button class="btn btn-sm btn-pine" @click="addTaskToQueue(cloneActiveTask)">加入内容队列</button>
                      <button class="btn btn-sm" @click="cloneActiveTask = null">收起</button>
                    </div>
                  </div>
                </div>
              </template>
              <template v-else-if="cloneActiveTask.status === 'FAILED'">
                <div class="row">
                  <span class="tag tag-cinnabar">生成失败</span>
                  <span class="small">{{ cloneActiveTask.errorMsg || '视频生成失败，请检查照片后重试' }}</span>
                  <span class="spacer"></span>
                  <button class="btn btn-sm" @click="cloneActiveTask = null">关闭</button>
                </div>
              </template>
            </div>
          </div>
        </div>

        <div v-if="mode === 'CLONE'" class="card">
          <div class="card-title">我的克隆人视频 <span class="spacer"></span>
            <span class="small muted">近 {{ cloneTasks.length }} 条</span>
          </div>
          <div class="clone-list">
            <div v-for="t in cloneTasks" :key="t.id" class="clone-row" :class="{ on: cloneActiveTask && cloneActiveTask.id === t.id }">
              <div class="clone-row-cover" :style="{ background: `linear-gradient(160deg, ${t.photoUrl ? '#222' : '#333'}, #111)` }">
                <img v-if="t.coverUrl || t.photoUrl" :src="api.fileUrl(t.coverUrl || t.photoUrl)" alt="" />
              </div>
              <div class="clone-row-main">
                <div class="row">
                  <b class="small">{{ t.title }}</b>
                  <span class="tag" :class="cloneStatusClass(t.status)">{{ cloneStatusName(t.status) }}</span>
                </div>
                <div class="small muted" style="margin-top: 4px">
                  {{ t.templateName }} · {{ engineName(t.engine) }} · {{ t.voiceName || '女声 · 亲切' }} · {{ t.presenterName }} · {{ formatTime(t.createdAt) }}
                  <template v-if="t.durationSeconds"> · {{ t.durationSeconds }} 秒</template>
                  <template v-if="t.actualCredits || t.estimatedCredits"> · {{ t.actualCredits || t.estimatedCredits }} 积分</template>
                </div>
                <div v-if="t.status === 'FAILED'" class="small" style="color: var(--cinnabar); margin-top: 4px">
                  {{ t.errorMsg || '视频生成失败，请重试' }}
                </div>
                <div v-else class="small muted script-preview" style="margin-top: 4px">{{ t.script }}</div>
              </div>
              <div class="clone-row-actions">
                <button v-if="t.status === 'DONE'" class="btn btn-sm" @click="previewTask(t)">查看</button>
                <button v-if="t.status === 'PENDING' || t.status === 'GENERATING'" class="btn btn-sm" @click="previewTask(t)">进度</button>
                <button v-if="t.status === 'DONE'" class="btn btn-sm btn-pine" @click="addTaskToQueue(t)">加入队列</button>
                <button class="btn btn-sm" :disabled="t.status === 'PENDING' || t.status === 'GENERATING'" @click="removeTask(t)">删除</button>
              </div>
            </div>
            <div v-if="!cloneTasks.length" class="empty">还没有生成过克隆人视频，上传一张照片试试吧</div>
          </div>
        </div>

        <div class="card">
          <div class="card-title">内容队列 <span class="spacer"></span>
            <div class="chip-tabs">
              <button v-for="f in filters" :key="f.value" :class="{ on: filter === f.value }" @click="filter = f.value">{{ f.label }}</button>
            </div>
          </div>
          <div class="content-list">
            <div v-for="c in filtered" :key="c.id" class="content-item">
              <div class="row">
                <span class="tag" :class="c.contentType === 'VIDEO' ? 'tag-cinnabar' : 'tag-plain'">{{ typeName(c.contentType) }}</span>
                <b class="small">{{ c.title }}</b>
                <span v-if="c.videoUrl" class="tag tag-jade">数字人视频</span>
                <span class="spacer"></span>
                <span class="tag" :class="statusClass(c.status)">{{ statusName(c.status) }}</span>
              </div>
              <p class="small muted script-preview">{{ plainText(c.script) }}</p>
              <div class="row" style="margin-top: 6px">
                <span class="small muted">{{ c.platform }} · {{ c.publishDate || '未发布' }}</span>
                <a v-if="c.publishUrl" :href="c.publishUrl" target="_blank" class="btn-link small">查看发布</a>
                <span class="spacer"></span>
                <span class="small muted" v-if="c.status === 'PUBLISHED'">播放 {{ c.views || 0 }} · 点赞 {{ c.likes || 0 }}</span>
                <a v-if="c.videoUrl" class="btn btn-sm" :href="api.fileUrl(c.videoUrl)" target="_blank">查看视频</a>
                <button class="btn btn-sm" v-if="c.status === 'QUEUE'" @click="setStatus(c, 'PRODUCING')">开始制作</button>
                <button class="btn btn-sm btn-pine" v-if="c.status === 'PRODUCING'" @click="openPublish(c)">发布</button>
                <button class="btn btn-sm" v-if="c.status === 'PUBLISHED'" @click="openMetrics(c)">回填数据</button>
              </div>

              <div v-if="publishId === c.id" class="stack" style="margin-top: 8px">
                <input v-model="publishUrlDraft" class="input" placeholder="粘贴发布后的链接（可选）" />
                <div class="row">
                  <span class="spacer"></span>
                  <button class="btn btn-sm" @click="publishId = null">取消</button>
                  <button class="btn btn-sm btn-primary" @click="confirmPublish(c)">确认已发布</button>
                </div>
              </div>

              <div v-if="metricsId === c.id" class="field-row" style="margin-top: 8px">
                <div class="field"><label>播放量</label><input v-model.number="metricsForm.views" type="number" class="input" /></div>
                <div class="field"><label>点赞数</label><input v-model.number="metricsForm.likes" type="number" class="input" /></div>
                <div class="field" style="justify-content: flex-end">
                  <div class="row">
                    <button class="btn btn-sm" @click="metricsId = null">取消</button>
                    <button class="btn btn-sm btn-primary" @click="saveMetrics(c)">保存</button>
                  </div>
                </div>
              </div>
            </div>
            <div v-if="!filtered.length" class="empty">这个状态下还没有内容</div>
          </div>
        </div>
      </div>

      <div class="card">
        <div class="card-title">本周内容节奏</div>
        <div class="week">
          <div v-for="d in week" :key="d.day" class="week-day">
            <span class="small muted">{{ d.day }}</span>
            <div class="week-dot" :class="{ on: d.count > 0 }"></div>
            <span class="small mono">{{ d.count }}</span>
          </div>
        </div>
        <div class="info-line" style="margin-top: 14px">
          建议节奏：每周 3 条短视频 + 2 条朋友圈。短视频负责拉新，朋友圈负责承接咨询。
        </div>
        <div class="info-line" style="margin-top: 10px">
          克隆人视频：拍一张正脸照，选模板、改文案，支持口型同步与极速模板两种方式，成片可直接加入内容队列。
        </div>
      </div>
    </div>

    <div v-if="cameraOpen" class="camera-mask" role="dialog" aria-modal="true" aria-label="拍照">
      <div class="camera-box">
        <div class="camera-view">
          <video ref="cameraVideo" autoplay playsinline muted></video>
        </div>
        <div class="camera-actions">
          <span class="small muted">请将正脸置于画面中央，光线充足</span>
          <span style="flex: 1"></span>
          <button type="button" class="btn btn-sm" @click="closeCamera">取消</button>
          <button type="button" class="btn btn-sm btn-primary" :disabled="cloneUploading" @click="shootPhoto">
            {{ cloneUploading ? '处理中…' : '拍摄并上传' }}
          </button>
        </div>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'
import exampleVideo from '../../assets/clone-example.mp4'
import examplePoster from '../../assets/clone-example.jpg'

const contents = ref([])
const topic = ref('')
const platform = ref('抖音')
const contentType = ref('VIDEO')
const draftTitle = ref('')
const draftScript = ref('')
const source = ref('')
const loading = ref(false)
const filter = ref('ALL')
const toast = ref('')
const publishId = ref(null)
const publishUrlDraft = ref('')
const metricsId = ref(null)
const metricsForm = reactive({ views: 0, likes: 0 })

const mode = ref('CONTENT')
const noticeTopic = ref('')
const noticeAudience = ref('全体家长')
const noticeTone = ref('formal')
const noticeLoading = ref(false)
const notice = reactive({ title: '', body: '', shortBody: '', momentText: '', source: '' })

// ===== 克隆人视频 =====
const cloneTemplates = ref([])
const cloneEngines = ref([])
const cloneEngine = ref('local')
const cloneVoices = ref([])
const cloneVoiceCode = ref('female_warm')
const cloneMeta = ref({ minSeconds: 3, maxSeconds: 20, maxChars: 70, maxConcurrentPerUser: 2, omniMaxConcurrent: 1, shootingTips: [] })
const cloneEstimate = ref(null)
const cloneEstimateLoading = ref(false)
const clonePhotoQuality = ref(null)
const clonePhotoChecking = ref(false)
let cloneEstimateTimer = null
let cloneEstimateSeq = 0
const cloneNow = ref(Date.now())
const cloneTemplateCode = ref('example')
const clonePhotoUrl = ref('')
const cloneUploading = ref(false)
const cloneScript = ref('')
const cloneScriptAuto = ref(true)
const clonePresenter = ref('')
const cloneTitle = ref('')
const cloneTasks = ref([])
const cloneSubmitting = ref(false)
const cloneActiveTask = ref(null)
const resultRef = ref(null)
const cameraInput = ref(null)
const albumInput = ref(null)
const cameraOpen = ref(false)
const cameraVideo = ref(null)
let cameraStream = null
let clonePollTimer = null

const selectedTemplate = computed(() =>
  cloneTemplates.value.find((t) => t.code === cloneTemplateCode.value) || cloneTemplates.value[0] || null)
const cloneEngineInfo = computed(() =>
  cloneEngines.value.find((e) => e.code === cloneEngine.value) || null)
const stageAccent = computed(() => selectedTemplate.value?.accentColor || '#e6b16a')
const stageText = computed(() => selectedTemplate.value?.textColor || '#fff6ea')
const stageStyle = computed(() => {
  const t = selectedTemplate.value
  return t ? { background: `linear-gradient(160deg, ${t.fromColor}, ${t.toColor})` } : { background: '#1a1a1a' }
})
const stageTintStyle = computed(() => {
  const t = selectedTemplate.value
  if (!t) return {}
  return { background: `linear-gradient(165deg, ${t.fromColor}55 0%, transparent 42%, ${t.toColor}88 100%)` }
})
const cloneCaptionPreview = computed(() => {
  const text = String(cloneScript.value || '').replace(/[，,。！？!?；;、：:\s]/g, '')
  if (!text) return ''
  const limited = text.slice(0, 20)
  return limited.length > 10 ? `${limited.slice(0, 10)}\n${limited.slice(10)}` : limited
})
const isActiveStatus = (status) => status === 'PENDING' || status === 'GENERATING'
const cloneWorking = computed(() => isActiveStatus(cloneActiveTask.value?.status))
const hasRunningTask = computed(() => cloneWorking.value || cloneTasks.value.some((t) => isActiveStatus(t.status)))
const cloneQualityLabel = (level) => ({ PASS: '合格', WARN: '有优化建议', FAIL: '不达标' }[level] || '检测中')
const cloneQualityTag = (level) => ({ PASS: 'tag-jade', WARN: 'tag-amber', FAIL: 'tag-cinnabar' }[level] || 'tag-plain')
const cloneEstimateReady = computed(() => {
  const e = cloneEstimate.value
  return !!e && e.valid && e.allowed && e.enough && !e.exceeded
})
const cloneCanGenerate = computed(() => !!clonePhotoUrl.value && !!cloneScript.value.trim()
  && !cloneSubmitting.value && !cloneWorking.value && !cloneUploading.value && !clonePhotoChecking.value
  && clonePhotoQuality.value?.level !== 'FAIL'
  && cloneEngineInfo.value?.available !== false
  && cloneEstimateReady.value)
const engineName = (code) => (code === 'omni' ? '口型同步' : '极速模板')
const cloneElapsed = computed(() => {
  const task = cloneActiveTask.value
  if (!task || !isActiveStatus(task.status) || !task.createdAt) return ''
  const start = new Date(String(task.createdAt).replace(' ', 'T')).getTime()
  if (!start) return ''
  const seconds = Math.max(0, Math.floor((cloneNow.value - start) / 1000))
  return `${String(Math.floor(seconds / 60)).padStart(2, '0')}:${String(seconds % 60).padStart(2, '0')}`
})

const filters = [
  { value: 'ALL', label: '全部' },
  { value: 'QUEUE', label: '队列' },
  { value: 'PRODUCING', label: '制作中' },
  { value: 'PUBLISHED', label: '已发布' }
]

const published = computed(() => contents.value.filter((c) => c.status === 'PUBLISHED').length)
const queue = computed(() => contents.value.filter((c) => c.status !== 'PUBLISHED'))
const filtered = computed(() => (filter.value === 'ALL' ? contents.value : contents.value.filter((c) => c.status === filter.value)))

const week = computed(() => {
  const names = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']
  return names.map((day) => ({
    day,
    count: contents.value.filter((c) => c.publishDate && dayName(c.publishDate) === day).length
  }))
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const plainText = (text) => String(text || '').replace(/\\n/g, '\n')

const typeName = (t) => ({ VIDEO: '口播', ARTICLE: '图文', SCRIPT: '朋友圈' }[t] || t)
const statusName = (s) => ({ QUEUE: '队列', PRODUCING: '制作中', PUBLISHED: '已发布' }[s] || s)
const statusClass = (s) => ({ PUBLISHED: 'tag-jade', PRODUCING: 'tag-amber', QUEUE: 'tag-plain' }[s] || 'tag-plain')
const cloneStatusName = (s) => ({ PENDING: '排队中', GENERATING: '生成中', DONE: '已完成', FAILED: '生成失败' }[s] || s)
const cloneStatusClass = (s) => ({ DONE: 'tag-jade', PENDING: 'tag-amber', GENERATING: 'tag-amber', FAILED: 'tag-cinnabar' }[s] || 'tag-plain')

const dayName = (date) => {
  const d = new Date(date)
  return ['周日', '周一', '周二', '周三', '周四', '周五', '周六'][d.getDay()]
}

const formatTime = (value) => {
  if (!value) return ''
  return String(value).replace('T', ' ').slice(5, 16)
}

const downloadName = (task) => `${String(task?.title || 'clone-video').replace(/[\\/:*?"<>|]/g, '_')}.mp4`

const load = async () => {
  try {
    contents.value = await api.contents({})
  } catch (e) {
    notify(e.message)
  }
}

const generate = async () => {
  loading.value = true
  draftTitle.value = ''
  draftScript.value = ''
  try {
    const data = await api.aiMarketingScript({ topic: topic.value, platform: platform.value, contentType: contentType.value })
    draftTitle.value = data.title
    draftScript.value = data.script
    source.value = data.source
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const save = async () => {
  try {
    await api.saveContent({
      title: draftTitle.value,
      contentType: contentType.value,
      platform: platform.value,
      script: draftScript.value
    })
    notify('已加入内容队列')
    reset()
    load()
  } catch (e) {
    notify(e.message)
  }
}

const reset = () => {
  draftTitle.value = ''
  draftScript.value = ''
  topic.value = ''
}

const generateNotice = async () => {
  if (!noticeTopic.value.trim()) return
  noticeLoading.value = true
  try {
    const data = await api.aiAnnouncement({
      topic: noticeTopic.value.trim(),
      audience: noticeAudience.value,
      tone: noticeTone.value
    })
    notice.title = data.title || ''
    notice.body = data.body || ''
    notice.shortBody = data.shortBody || ''
    notice.momentText = data.momentText || ''
    notice.source = data.source || ''
  } catch (e) {
    notify(e.message)
  } finally {
    noticeLoading.value = false
  }
}

const copyNotice = async (field) => {
  const text = notice[field] || ''
  try {
    await navigator.clipboard.writeText(text)
    notify('已复制，可直接发送')
  } catch (e) {
    notify(text)
  }
}

const setStatus = async (content, status) => {
  try {
    await api.updateContentStatus(content.id, status)
    notify('状态已更新')
    load()
  } catch (e) {
    notify(e.message)
  }
}

const openPublish = (content) => {
  publishId.value = content.id
  publishUrlDraft.value = content.publishUrl || ''
}

const confirmPublish = async (content) => {
  try {
    await api.updateContentStatus(content.id, 'PUBLISHED', publishUrlDraft.value)
    publishId.value = null
    publishUrlDraft.value = ''
    notify('已标记发布，记得回填播放与点赞数据')
    load()
  } catch (e) {
    notify(e.message)
  }
}

const openMetrics = (content) => {
  metricsId.value = content.id
  metricsForm.views = content.views || 0
  metricsForm.likes = content.likes || 0
}

const saveMetrics = async (content) => {
  try {
    await api.contentMetrics(content.id, { views: metricsForm.views, likes: metricsForm.likes })
    metricsId.value = null
    notify('数据已回填')
    load()
  } catch (e) {
    notify(e.message)
  }
}

// ===== 克隆人视频逻辑 =====
const applyName = (text, oldName, newName) => {
  if (!oldName || oldName === newName) return String(text || '')
  return String(text || '').split(oldName).join(newName)
}

const fillTemplateDefaults = () => {
  const tpl = selectedTemplate.value
  if (!tpl) return
  clonePresenter.value = tpl.defaultPresenter
  cloneTitle.value = ''
  cloneScriptAuto.value = true
  cloneScript.value = applyName(tpl.defaultScript, tpl.defaultPresenter, clonePresenter.value)
}

const selectTemplate = (code) => {
  if (cloneTemplateCode.value === code) return
  cloneTemplateCode.value = code
  fillTemplateDefaults()
}

watch([clonePresenter, selectedTemplate], () => {
  const tpl = selectedTemplate.value
  if (!tpl || !cloneScriptAuto.value) return
  cloneScript.value = applyName(tpl.defaultScript, tpl.defaultPresenter, clonePresenter.value.trim() || tpl.defaultPresenter)
})

const loadCloneOptions = async () => {
  try {
    const data = await api.cloneVideoOptions()
    cloneEngines.value = data?.engines || []
    cloneVoices.value = data?.voices || []
    if (data?.defaultVoice) cloneVoiceCode.value = data.defaultVoice
    cloneMeta.value = {
      minSeconds: data?.minSeconds ?? 3,
      maxSeconds: data?.maxSeconds ?? 20,
      maxChars: data?.maxChars ?? 70,
      maxConcurrentPerUser: data?.maxConcurrentPerUser ?? 2,
      omniMaxConcurrent: data?.omniMaxConcurrent ?? 1,
      shootingTips: data?.shootingTips || []
    }
    const preferred = cloneEngines.value.find((e) => e.code === data?.defaultEngine && e.available)
      || cloneEngines.value.find((e) => e.available)
    if (preferred) cloneEngine.value = preferred.code
    else if (data?.defaultEngine) cloneEngine.value = data.defaultEngine
  } catch (e) {
    if (mode.value === 'CLONE') notify(e.message)
  }
}

const refreshCloneEstimate = async () => {
  const script = cloneScript.value.trim()
  if (!script) {
    cloneEstimate.value = null
    cloneEstimateLoading.value = false
    return
  }
  const seq = ++cloneEstimateSeq
  cloneEstimateLoading.value = true
  try {
    const res = await api.cloneVideoEstimate({ script, engine: cloneEngine.value })
    if (seq === cloneEstimateSeq) cloneEstimate.value = res
  } catch (e) {
    if (seq === cloneEstimateSeq) {
      cloneEstimate.value = { valid: false, allowed: true, enough: true, exceeded: false, message: e.message || '预估失败，请稍后重试' }
    }
  } finally {
    if (seq === cloneEstimateSeq) cloneEstimateLoading.value = false
  }
}

watch([cloneScript, cloneEngine, cloneEngineInfo], () => {
  if (cloneEstimateTimer) clearTimeout(cloneEstimateTimer)
  cloneEstimateTimer = setTimeout(refreshCloneEstimate, 320)
})

const loadCloneTemplates = async () => {
  try {
    cloneTemplates.value = (await api.cloneVideoTemplates()) || []
    if (!cloneTemplates.value.some((t) => t.code === cloneTemplateCode.value)) {
      cloneTemplateCode.value = cloneTemplates.value[0]?.code || 'warm'
    }
    fillTemplateDefaults()
  } catch (e) {
    if (mode.value === 'CLONE') notify(e.message)
  }
}

const loadCloneTasks = async () => {
  try {
    cloneTasks.value = (await api.cloneVideos()) || []
    const current = cloneActiveTask.value
    if (current && isActiveStatus(current.status)) {
      const fresh = cloneTasks.value.find((t) => t.id === current.id)
      if (fresh) cloneActiveTask.value = fresh
    }
    if (hasRunningTask.value) startClonePolling()
  } catch (e) {
    if (mode.value === 'CLONE') notify(e.message)
  }
}

const pollClone = async () => {
  cloneNow.value = Date.now()
  const active = cloneActiveTask.value
  if (active && isActiveStatus(active.status)) {
    try {
      const fresh = await api.cloneVideo(active.id)
      cloneActiveTask.value = fresh
      const index = cloneTasks.value.findIndex((t) => t.id === fresh.id)
      if (index >= 0) cloneTasks.value.splice(index, 1, fresh)
      if (fresh.status === 'DONE') {
        notify('克隆人视频生成完成，可以预览和下载了')
        loadCloneTasks()
      } else if (fresh.status === 'FAILED') {
        notify(fresh.errorMsg || '视频生成失败，请稍后重试')
        loadCloneTasks()
      }
    } catch (e) {
      // 轮询临时失败不打断，下一轮继续
    }
  }
  if (cloneTasks.value.some((t) => isActiveStatus(t.status))) {
    try {
      cloneTasks.value = (await api.cloneVideos()) || []
    } catch (e) {
      // 同上
    }
  }
  if (!hasRunningTask.value) stopClonePolling()
}

const startClonePolling = () => {
  cloneNow.value = Date.now()
  if (clonePollTimer) return
  clonePollTimer = setInterval(pollClone, 2000)
}

const stopClonePolling = () => {
  if (clonePollTimer) {
    clearInterval(clonePollTimer)
    clonePollTimer = null
  }
}

const pickPhoto = (kind) => {
  if (cloneUploading.value) return
  if (kind === 'camera') {
    // 手机端直接用系统相机（capture=user），电脑端优先用摄像头拍摄
    const touch = window.matchMedia && window.matchMedia('(pointer: coarse)').matches
    if (touch || !navigator.mediaDevices?.getUserMedia) {
      cameraInput.value?.click()
      return
    }
    openCamera()
  } else {
    albumInput.value?.click()
  }
}

const stopCameraStream = () => {
  if (cameraStream) {
    cameraStream.getTracks().forEach((track) => track.stop())
    cameraStream = null
  }
  if (cameraVideo.value) {
    cameraVideo.value.srcObject = null
  }
}

const closeCamera = () => {
  stopCameraStream()
  cameraOpen.value = false
}

const openCamera = async () => {
  cameraOpen.value = true
  await nextTick()
  try {
    const stream = await navigator.mediaDevices.getUserMedia({
      video: { facingMode: 'user', width: { ideal: 1280 }, height: { ideal: 720 } },
      audio: false
    })
    if (!cameraOpen.value) {
      stream.getTracks().forEach((track) => track.stop())
      return
    }
    cameraStream = stream
    if (cameraVideo.value) {
      cameraVideo.value.srcObject = stream
      await cameraVideo.value.play().catch(() => {})
    }
  } catch (e) {
    closeCamera()
    notify('无法打开摄像头，请直接上传照片')
    cameraInput.value?.click()
  }
}

const shootPhoto = async () => {
  const video = cameraVideo.value
  if (!video || !video.videoWidth) {
    notify('摄像头还没准备好，请稍等一下')
    return
  }
  const maxSide = 1600
  const scale = Math.min(1, maxSide / Math.max(video.videoWidth, video.videoHeight))
  const width = Math.max(1, Math.round(video.videoWidth * scale))
  const height = Math.max(1, Math.round(video.videoHeight * scale))
  const canvas = document.createElement('canvas')
  canvas.width = width
  canvas.height = height
  const ctx = canvas.getContext('2d')
  // 电脑端预览做了镜像，拍摄结果同样镜像，保持所见即所得
  ctx.translate(width, 0)
  ctx.scale(-1, 1)
  ctx.drawImage(video, 0, 0, width, height)
  const blob = await new Promise((resolve) => canvas.toBlob(resolve, 'image/jpeg', 0.9))
  if (!blob) {
    notify('拍摄失败，请重试')
    return
  }
  closeCamera()
  await uploadPhotoBlob(blob)
}

const checkClonePhotoQuality = async () => {
  if (!clonePhotoUrl.value) {
    clonePhotoQuality.value = null
    return
  }
  clonePhotoChecking.value = true
  clonePhotoQuality.value = null
  try {
    clonePhotoQuality.value = await api.cloneVideoPhotoCheck({ photoUrl: clonePhotoUrl.value })
  } catch (e) {
    clonePhotoQuality.value = {
      level: 'WARN', score: 0, width: 0, height: 0, issues: [],
      summary: e.message || '照片检测失败，请确认照片清晰后重试', tips: cloneMeta.value.shootingTips || []
    }
  } finally {
    clonePhotoChecking.value = false
  }
}

const uploadPhotoBlob = async (blob) => {
  cloneUploading.value = true
  clonePhotoQuality.value = null
  try {
    const compressed = new File([blob], 'clone-photo.jpg', { type: 'image/jpeg' })
    const result = await api.uploadFile(compressed)
    clonePhotoUrl.value = result.url
    if (cloneActiveTask.value && !isActiveStatus(cloneActiveTask.value.status)) {
      cloneActiveTask.value = null
    }
    await checkClonePhotoQuality()
    const quality = clonePhotoQuality.value
    if (quality?.level === 'FAIL') {
      notify('照片质量不达标，请按检测提示重新上传')
    } else if (quality?.level === 'WARN') {
      notify('照片已上传，建议先查看照片检测提示')
    } else {
      notify('照片质量良好，选好模板就可以生成了')
    }
  } catch (e) {
    notify(e.message || '照片上传失败，请重试')
  } finally {
    cloneUploading.value = false
  }
}

const compressImage = (file) => new Promise((resolve, reject) => {
  const objectUrl = URL.createObjectURL(file)
  const img = new Image()
  img.onload = () => {
    try {
      const maxSide = 1600
      const scale = Math.min(1, maxSide / Math.max(img.width, img.height))
      const width = Math.max(1, Math.round(img.width * scale))
      const height = Math.max(1, Math.round(img.height * scale))
      const canvas = document.createElement('canvas')
      canvas.width = width
      canvas.height = height
      const ctx = canvas.getContext('2d')
      ctx.fillStyle = '#ffffff'
      ctx.fillRect(0, 0, width, height)
      ctx.drawImage(img, 0, 0, width, height)
      URL.revokeObjectURL(objectUrl)
      canvas.toBlob((blob) => {
        if (blob) resolve(blob)
        else reject(new Error('照片处理失败，请换一张试试'))
      }, 'image/jpeg', 0.88)
    } catch (err) {
      URL.revokeObjectURL(objectUrl)
      reject(new Error('照片处理失败，请换一张试试'))
    }
  }
  img.onerror = () => {
    URL.revokeObjectURL(objectUrl)
    reject(new Error('无法读取这张照片，请换一张 JPG 或 PNG 照片'))
  }
  img.src = objectUrl
})

const onClonePhotoPicked = async (event) => {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  if (!String(file.type || '').startsWith('image/')) {
    notify('请选择照片文件')
    return
  }
  if (file.size > 15 * 1024 * 1024) {
    notify('照片不能超过 15MB')
    return
  }
  cloneUploading.value = true
  try {
    const blob = await compressImage(file)
    await uploadPhotoBlob(blob)
  } catch (e) {
    notify(e.message || '照片上传失败，请重试')
    cloneUploading.value = false
  }
}

const scrollToResult = async () => {
  await nextTick()
  resultRef.value?.scrollIntoView({ behavior: 'smooth', block: 'center' })
}

const generateClone = async () => {
  if (!clonePhotoUrl.value) {
    notify('请先拍照或上传一张正脸照片')
    return
  }
  if (clonePhotoQuality.value?.level === 'FAIL') {
    notify('照片质量不达标，请按检测提示重新上传')
    return
  }
  if (!cloneScript.value.trim()) {
    notify('请填写口播文案')
    return
  }
  if (cloneEstimate.value && (!cloneEstimate.value.valid || !cloneEstimate.value.allowed || !cloneEstimate.value.enough)) {
    notify(cloneEstimate.value.denyReason || cloneEstimate.value.message || '当前暂不可生成，请检查文案与额度')
    return
  }
  cloneSubmitting.value = true
  try {
    const task = await api.createCloneVideo({
      photoUrl: clonePhotoUrl.value,
      templateCode: cloneTemplateCode.value,
      title: cloneTitle.value.trim(),
      script: cloneScript.value.trim(),
      presenterName: clonePresenter.value.trim(),
      voiceCode: cloneVoiceCode.value,
      engine: cloneEngine.value
    })
    cloneNow.value = Date.now()
    cloneActiveTask.value = task
    cloneTasks.value = [task, ...cloneTasks.value.filter((t) => t.id !== task.id)]
    startClonePolling()
    const estimate = cloneEstimate.value
    notify(estimate?.estimatedCredits
      ? `已提交生成，预计 ${estimate.estimatedSeconds} 秒 / ${estimate.estimatedCredits} 积分`
      : '已提交生成，正在合成语音与画面')
    scrollToResult()
  } catch (e) {
    notify(e.message)
  } finally {
    cloneSubmitting.value = false
  }
}

watch(() => cloneActiveTask.value?.status, (status) => {
  if (status === 'DONE' || status === 'FAILED') scrollToResult()
})

const previewTask = (task) => {
  cloneActiveTask.value = task
  if (isActiveStatus(task.status)) startClonePolling()
  scrollToResult()
}

const addTaskToQueue = async (task) => {
  if (!task?.videoUrl) return
  try {
    await api.saveContent({
      title: task.title,
      contentType: 'VIDEO',
      platform: '抖音',
      script: task.script,
      videoUrl: task.videoUrl,
      coverUrl: task.coverUrl || task.photoUrl
    })
    notify('已加入内容队列')
    load()
  } catch (e) {
    notify(e.message)
  }
}

const removeTask = async (task) => {
  if (!window.confirm(`删除「${task.title}」这个克隆人视频？`)) return
  try {
    await api.deleteCloneVideo(task.id)
    if (cloneActiveTask.value?.id === task.id) cloneActiveTask.value = null
    notify('已删除')
    loadCloneTasks()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(() => {
  load()
  loadCloneOptions()
  loadCloneTemplates()
  loadCloneTasks()
})

onBeforeUnmount(() => {
  stopClonePolling()
  if (cloneEstimateTimer) clearTimeout(cloneEstimateTimer)
  closeCamera()
})
</script>

<style scoped>
.content-list { display: flex; flex-direction: column; gap: 10px; margin-top: 12px; }
.content-item { border: 1px solid var(--line); border-radius: var(--r-sm); padding: 11px 13px; background: #fff; }
.script-preview { margin-top: 4px; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; white-space: pre-line; }
.week { display: flex; flex-direction: column; gap: 9px; margin-top: 14px; }
.week-day { display: grid; grid-template-columns: 40px 1fr 24px; align-items: center; gap: 10px; }
.week-dot { height: 8px; border-radius: 4px; background: var(--c-surface-3); }
.week-dot.on { background: linear-gradient(90deg, var(--cinnabar), var(--seal-border)); }

.clone-panel { margin-top: 12px; }
.clone-templates { display: flex; gap: 10px; overflow-x: auto; padding: 2px 2px 8px; }
.engine-tabs { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; margin: 4px 0 14px; }
.engine-tab { text-align: left; border: 1.5px solid var(--line); background: #fff; border-radius: 12px; padding: 10px 12px; cursor: pointer; display: flex; flex-direction: column; gap: 4px; transition: .15s; }
.engine-tab:hover:not(:disabled) { border-color: var(--line-strong, #d8d2c6); }
.engine-tab.on { border-color: var(--pine); background: rgba(31, 61, 51, .04); box-shadow: 0 3px 10px rgba(31, 61, 51, .1); }
.engine-tab:disabled { opacity: .55; cursor: not-allowed; }
.engine-tab-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.engine-tab-head b { font-size: 13px; color: var(--ink-1); }
.engine-eta { font-size: 11px; color: var(--pine); background: rgba(31, 61, 51, .08); padding: 2px 7px; border-radius: 999px; white-space: nowrap; }
.engine-desc { font-size: 11.5px; color: var(--ink-3); line-height: 1.5; }
.stage-elapsed { font-style: normal; font-size: 10.5px; color: rgba(255, 255, 255, .88); background: rgba(0, 0, 0, .38); padding: 2px 8px; border-radius: 999px; }
.tpl-card { flex: 0 0 112px; border: 2px solid transparent; background: #fff; border-radius: 14px; padding: 5px; text-align: left; cursor: pointer; transition: .15s; display: flex; flex-direction: column; gap: 3px; }
.tpl-card:hover { border-color: var(--line-strong, #d8d2c6); }
.tpl-card.on { border-color: var(--pine); box-shadow: 0 4px 14px rgba(31, 61, 51, .16); }
.tpl-card b { font-size: 12.5px; color: var(--ink-1); padding: 0 2px; }
.tpl-card > span { font-size: 11px; color: var(--ink-3); padding: 0 2px 2px; }
.tpl-thumb { position: relative; width: 100%; aspect-ratio: 9 / 16; border-radius: 10px; overflow: hidden; }
.tpl-thumb video, .tpl-thumb img { width: 100%; height: 100%; object-fit: cover; display: block; }
.tpl-tint { position: absolute; inset: 0; }
.tpl-glow { position: absolute; width: 74px; height: 74px; border-radius: 50%; right: -18px; top: 14px; opacity: .26; filter: blur(2px); }
.tpl-ring { position: absolute; width: 56px; height: 56px; border-radius: 50%; border: 2px solid; left: 12px; bottom: 18px; opacity: .55; }
.tpl-accent { position: absolute; left: 10px; top: 10px; width: 22px; height: 4px; border-radius: 4px; opacity: .9; }
.tpl-chip { position: absolute; left: 6px; bottom: 6px; font-size: 10px; color: #fff; background: rgba(0, 0, 0, .56); padding: 2px 5px; border-radius: 6px; }

.clone-editor { display: grid; grid-template-columns: 236px minmax(0, 1fr); gap: 16px; margin-top: 6px; align-items: start; }
.clone-stage-wrap { display: flex; flex-direction: column; gap: 8px; }
.clone-stage { position: relative; width: 100%; aspect-ratio: 9 / 16; border-radius: 18px; overflow: hidden; color: #fff; box-shadow: 0 10px 26px rgba(24, 20, 16, .22); }
.stage-photo { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: cover; display: block; }
.stage-empty { position: absolute; inset: 0; display: flex; align-items: center; justify-content: center; text-align: center; font-size: 12.5px; color: rgba(255, 255, 255, .72); line-height: 1.7; padding: 0 18px; }
.stage-tint { position: absolute; inset: 0; pointer-events: none; }
.stage-top { position: absolute; left: 10px; right: 10px; top: 10px; display: flex; }
.stage-badge { display: inline-flex; align-items: center; gap: 5px; font-size: 10px; padding: 3px 8px; border-radius: 999px; border: 1px solid; background: rgba(12, 10, 8, .5); backdrop-filter: blur(4px); white-space: nowrap; max-width: 100%; overflow: hidden; text-overflow: ellipsis; }
.stage-badge i { width: 5px; height: 5px; border-radius: 50%; flex: 0 0 auto; }
.stage-bottom { position: absolute; left: 0; right: 0; bottom: 0; padding: 10px 10px 8px; display: flex; flex-direction: column; gap: 6px; background: linear-gradient(180deg, transparent, rgba(6, 8, 12, .82) 42%); }
.stage-name { border-left: 3px solid; padding-left: 7px; display: flex; flex-direction: column; gap: 1px; background: rgba(8, 10, 14, .3); border-radius: 0 8px 8px 0; padding-top: 3px; padding-bottom: 3px; }
.stage-name b { font-size: 13px; line-height: 1.2; }
.stage-name span { font-size: 9px; opacity: .92; }
.stage-caption { font-size: 11.5px; line-height: 1.45; text-align: center; background: rgba(8, 10, 14, .66); border-radius: 9px; padding: 5px 8px; white-space: pre-line; min-height: 22px; }
.stage-mark { text-align: right; font-size: 9px; opacity: .72; }
.stage-progress { position: absolute; inset: 0; background: rgba(8, 10, 12, .66); backdrop-filter: blur(2px); display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 6px; text-align: center; padding: 0 16px; }
.stage-progress b { font-size: 13px; }
.stage-progress span:last-child { font-size: 11px; color: rgba(255, 255, 255, .75); }
.clone-photo-actions { display: flex; gap: 8px; }
.clone-photo-actions .btn { flex: 1; justify-content: center; }
.clone-form { min-width: 0; }
/* 照片质量检测与拍摄提示 */
.clone-quality { border: 1px solid var(--line); border-radius: 10px; padding: 9px 11px; margin-bottom: 10px; background: #fff; display: flex; flex-direction: column; gap: 6px; }
.clone-quality.checking { font-size: 12px; color: var(--ink-3); }
.clone-quality.pass { border-color: #CFE0D6; background: #F7FBF8; }
.clone-quality.warn { border-color: #F0D9A8; background: #FFFBF2; }
.clone-quality.fail { border-color: #F0C2BE; background: #FFF6F5; }
.clone-quality-list { display: flex; flex-direction: column; gap: 4px; }
.clone-quality-item { display: flex; flex-direction: column; gap: 1px; padding: 5px 8px; border-radius: 8px; background: rgba(255, 255, 255, .72); border: 1px solid var(--line); }
.clone-quality-item b { font-size: 11.5px; color: var(--amber); }
.clone-quality-item.blocking b { color: var(--cinnabar); }
.clone-quality-item span { font-size: 11.5px; color: var(--ink-2); line-height: 1.5; }
.clone-tips { display: flex; flex-direction: column; gap: 3px; margin-bottom: 10px; padding: 8px 10px; border-radius: 8px; background: var(--c-surface-2); font-size: 11.5px; color: var(--ink-3); line-height: 1.5; }
.clone-tips b { color: var(--ink-2); }
/* 预置音色 */
.voice-grid { display: flex; flex-wrap: wrap; gap: 7px; margin-top: 4px; }
.voice-chip { text-align: left; border: 1px solid var(--line); background: #fff; border-radius: 10px; padding: 6px 9px; cursor: pointer; display: flex; flex-direction: column; gap: 1px; flex: 1 1 128px; min-width: 0; transition: .15s; }
.voice-chip b { font-size: 12px; color: var(--ink-1); }
.voice-chip span { font-size: 10.5px; color: var(--ink-3); line-height: 1.4; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.voice-chip:hover:not(:disabled) { border-color: var(--line-strong, #d8d2c6); }
.voice-chip.on { border-color: var(--pine); background: rgba(31, 61, 51, .05); box-shadow: 0 2px 8px rgba(31, 61, 51, .08); }
.voice-chip:disabled { opacity: .6; cursor: not-allowed; }
/* 生成前预估时长与扣费 */
.clone-estimate { margin-top: 10px; border: 1px solid var(--line); border-radius: 10px; padding: 9px 11px; background: var(--c-surface-2); font-size: 12px; color: var(--ink-2); display: flex; flex-direction: column; gap: 4px; }
.clone-estimate b { color: var(--pine-deep); }
.clone-estimate.bad { border-color: #F0C2BE; background: #FFF6F5; }
.clone-estimate-msg { color: var(--cinnabar); font-size: 11.5px; line-height: 1.5; }
.clone-result-card { margin-top: 14px; border: 1px solid var(--line); border-radius: var(--r-sm); background: var(--card); padding: 12px 14px; }
.clone-result-grid { display: grid; grid-template-columns: 168px minmax(0, 1fr); gap: 14px; align-items: start; }
.clone-result-video { width: 100%; aspect-ratio: 9 / 16; object-fit: cover; border-radius: 12px; background: #0b0b0d; display: block; }
.clone-result-info { min-width: 0; }

.clone-list { display: flex; flex-direction: column; gap: 10px; margin-top: 12px; }
.clone-row { display: flex; gap: 12px; align-items: flex-start; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 10px 12px; background: #fff; }
.clone-row.on { border-color: var(--pine); box-shadow: 0 0 0 2px rgba(31, 61, 51, .08); }
.clone-row-cover { width: 54px; height: 96px; border-radius: 8px; overflow: hidden; flex: 0 0 auto; background: #1c1c1e; }
.clone-row-cover img { width: 100%; height: 100%; object-fit: cover; display: block; }
.clone-row-main { flex: 1; min-width: 0; }
.clone-row-actions { display: flex; flex-direction: column; gap: 6px; flex: 0 0 auto; align-items: stretch; }
.clone-row-actions .btn { justify-content: center; white-space: nowrap; }

.camera-mask { position: fixed; inset: 0; z-index: 80; background: rgba(8, 10, 12, .72); display: flex; align-items: center; justify-content: center; padding: 20px; }
.camera-box { width: min(620px, 94vw); background: var(--card); border-radius: 16px; padding: 12px; box-shadow: 0 18px 50px rgba(0, 0, 0, .35); }
.camera-view { width: 100%; aspect-ratio: 4 / 3; background: #111; border-radius: 12px; overflow: hidden; }
.camera-view video { width: 100%; height: 100%; object-fit: cover; display: block; transform: scaleX(-1); }
.camera-actions { display: flex; align-items: center; gap: 8px; margin-top: 10px; flex-wrap: wrap; }

@media (max-width: 920px) {
  .clone-editor { grid-template-columns: 1fr; }
  .clone-stage-wrap { max-width: 240px; margin: 0 auto; width: 100%; }
  .clone-result-grid { grid-template-columns: 132px minmax(0, 1fr); }
  .clone-row { flex-wrap: wrap; }
  .clone-row-actions { flex-direction: row; flex-wrap: wrap; width: 100%; }
}
</style>
