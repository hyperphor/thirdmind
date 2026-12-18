# BUG
Visualization on AMMDI/Quantified not working

Probablyd didn't get ported from goddinpotty? Fix

# Intelligent Web Monitoring
- keeps track of browser history
- figures out work-clusters
- makes them avaialable in some way: 
 say, by adding guide pages as in That Other Use Case.
 
 This seems like such a simple and obvious idea I'm surprised if it doesn't exist. Doesn't matter though.

# IDEA
Automatic linking! Named entity (page) recognition etc. Stupid to have to do this by hand all the time

Workflow TBD

Note: perfectly possible to agentify it and do it subtly, eg, only pick the most salient point in a block/sentence/whatever, or only link if existing link density is low.

Random (but good) idea: for these random curation agents, let them make a proposal list, that gets shown to user through thirdmind (it has a webserver you know), lets the user approve/choose. 
Should remember so user isnt asked twice. 
Use for: url titles, linking, spelling, grammar, you name it. 


# Config issues (from new install on Emergence)
Config files should support "~/foo" syntax (everything should really)

Should be default:
 :write? true                           ; allow writing commnns


# AskClaude configurability

Claude calls now go through ellum (claude.clj), which already does other providers.
Should be able to choose Provider and model, and customized Tags
Shouldirh support multiple tags (eg #AskClaude and #AskNeon)
Should support custom providers like vgr_zirp #AskVGR hah

{:askllm [{:provider :openai :model "gpt4o" :prompt "someting" :tag "#AskGPT"}
..]}

# CSS
##  pre-hover Links need to be a bit more visible

